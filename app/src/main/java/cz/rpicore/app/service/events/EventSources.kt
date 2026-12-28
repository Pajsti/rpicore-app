package cz.rpicore.app.service.events

import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.json.strings
import cz.rpicore.app.core.model.Advice
import cz.rpicore.app.core.model.ModStatus
import cz.rpicore.app.core.model.Modules
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.model.CamFiles
import cz.rpicore.app.core.model.PiTime
import cz.rpicore.app.core.net.RpiClient
import cz.rpicore.app.core.net.RpiError
import kotlinx.serialization.json.JsonElement

private val HM = java.time.format.DateTimeFormatter.ofPattern("H:mm")
private fun hhmm(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(PiTime.zone).format(HM)

/**
 * Fallback F-1 (NOTIFICATIONS §9): odvození událostí z rozdílu dvou `/api/status`.
 * Čistá funkce → unit testy. Po výpadku se stejnou funkcí provede „resync“ (jedna událost za změnu, ne replay).
 */
object StatusDiff {
    fun events(prev: Status?, cur: Status, now: Long = System.currentTimeMillis()): List<RpiEvent> {
        if (prev == null) return emptyList()
        if (prev.host.hostname.isNotEmpty() && prev.host.hostname != cur.host.hostname) return emptyList() // jiný server
        val out = mutableListOf<RpiEvent>()
        val host = cur.host.hostname

        // Moduly
        for ((name, m) in cur.modules) {
            val old = prev.modules[name]?.status ?: continue
            if (old == m.status) continue
            if (m.status == ModStatus.ERROR) out += RpiEvent(
                key = "mod:$host:$name:error:${now / 30_000}", type = "module.status_changed", category = Category.MODULE_ERROR,
                important = true, title = "Modul ${Modules.title(name)} skončil chybou", text = "Stav: ${old.label} → ${m.status.label}",
                module = name, tsMs = now, mergeGroup = "mod:$name",
            ) else out += RpiEvent(
                key = "mod:$host:$name:${m.status}:${now / 30_000}", type = "module.status_changed", category = Category.MODULE_STATE,
                important = false, title = "Modul ${Modules.title(name)}: ${m.status.label}", text = "Stav: ${old.label} → ${m.status.label}",
                module = name, tsMs = now, mergeGroup = "modstate:$name",
            )
        }

        // Krmení – výsledek (last_feed.ts se změnil)
        val lf = cur.feeder?.lastFeed
        if (lf != null && lf.ts.isNotEmpty() && lf.ts != prev.feeder?.lastFeed?.ts) {
            val ok = lf.result == "ok"
            out += RpiEvent(
                key = "feed:$host:${lf.ts}", type = "fishfeeder.fed", category = Category.FEEDER, important = !ok,
                title = if (ok) "Nakrmeno" else "Krmení: ${lf.result}",
                text = "Zdroj: ${lf.source}" + (lf.cycles?.let { ", cyklů $it" } ?: ""), module = "fishfeeder", tsMs = now,
            )
        }

        // Zátěž – jen nově vzniklé problémy (hystereze = až po zmizení se může znovu ohlásit)
        val newIssues = cur.advice.issues - prev.advice.issues.toSet()
        for (issue in newIssues) {
            val s = cur.stats
            val detail = when (issue) {
                "overheating" -> s.cpuTemp?.let { "Teplota CPU %.1f °C".format(I18n.locale, it) }
                "high CPU" -> s.cpuPercent?.let { "CPU %.0f %%".format(it) }
                "high RAM" -> s.ramPercent?.let { "RAM %.0f %%".format(it) }
                else -> null
            } ?: issue
            out += RpiEvent(
                key = "load:$host:$issue:${now / 60_000}", type = "system.alert", category = Category.LOAD,
                important = issue == "overheating", title = Advice.ISSUES[issue]?.replaceFirstChar { it.uppercase() } ?: "Zátěž: $issue",
                text = detail + (cur.advice.candidates.firstOrNull()?.let { " · nejnáročnější: ${Modules.title(it.first)}" } ?: ""),
                module = "utility", tsMs = now, mergeGroup = "load:$issue",
            )
        }
        return out
    }

    /**
     * Pohyb z `camera.get_status_info.motion_count` (roste; po restartu kamery začíná od nuly, takže menší číslo
     * = tolik pohybů od restartu). Čas je v klíči kvůli tomu, že se počty po restartu opakují.
     */
    fun motion(prevCount: Int?, count: Int, host: String, now: Long): RpiEvent? {
        val delta = when { prevCount == null -> 0; count < prevCount -> count; else -> count - prevCount }
        if (delta <= 0) return null
        val time = hhmm(now)
        return RpiEvent(
            key = "motion:$host:$count:$now", type = "camera.motion", category = Category.MOTION, important = true,
            title = "Pohyb zaznamenán", text = if (delta > 1) "$time · ${delta}× od poslední kontroly" else "v $time",
            module = "camera", tsMs = now, mergeGroup = "motion",
        )
    }
}

/** Klíč má každý výpadek vlastní – se společným by se všechny další zahodily jako duplicita prvního. */
fun outageEvent(since: Long, reason: String, now: Long) =
    RpiEvent("down:$since", "client.server_down", Category.SERVER, true, "RPIcore nedostupný", reason, mergeGroup = "down", tsMs = now)

/**
 * Motion from `motion_count`, only for the time when the server doesn't push events. A pushed motion must not be
 * reported a second time, so a count is compared only with one that was also read without push.
 */
class MotionPoll(private var count: Int?) {
    private var stale = true
    private var reportedAt = 0L

    /** Push is on: it reports everything, including what happened while it was interrupted. */
    @Synchronized
    fun pushed() { stale = true }

    @Synchronized
    fun next(newCount: Int, push: Boolean, host: String, now: Long): RpiEvent? {
        val ev = if (push || stale) null else StatusDiff.motion(count, newCount, host, now)
        count = newCount
        stale = push
        if (ev != null) reportedAt = now
        return ev
    }

    /** The push came back and repeats motions that were reported from the count in the meantime. */
    @Synchronized
    fun alreadyReported(e: RpiEvent) = e.category == Category.MOTION && e.tsMs <= reportedAt
}

/**
 * S-1 (`GET /api/events/stream`) – pokud server endpoint nemá (404), vrací [Unsupported] a služba jede na pollingu.
 * Formát dle NOTIFICATIONS §2: `id:`, `event:`, `data: {"ts","event","data"}`.
 */
class SseEventSource(private val client: RpiClient) {
    object Unsupported : Exception("Server nemá /api/events/stream (S-1)")

    data class SseMessage(val id: Long?, val event: String, val data: JsonElement?)

    /** [onOpen] se zavolá hned po navázání streamu – push je aktivní i když se zrovna nic neděje (jen pingy). */
    suspend fun run(lastId: Long?, onOpen: suspend () -> Unit = {}, onMessage: suspend (SseMessage) -> Unit) = try {
        val headers = buildMap { put("Accept", "text/event-stream"); lastId?.let { put("Last-Event-ID", it.toString()) } }
        client.stream("/api/events/stream" + (lastId?.let { "?since=$it" } ?: ""), readTimeoutMs = 60_000, headers = headers) { r ->
            if (r.header("Content-Type")?.startsWith("text/event-stream") != true) throw Unsupported
            onOpen()
            val src = r.body.source()
            var id: Long? = null; var ev = "message"; val data = StringBuilder()
            while (true) {
                val line = src.readUtf8Line() ?: break // konec = server zavřel (HTTP/1.0)
                when {
                    line.isEmpty() -> {
                        if (data.isNotEmpty()) {
                            val j = runCatching { RpiJson.parseToJsonElement(data.toString()) }.getOrNull()
                            onMessage(SseMessage(id, ev, j))
                        }
                        ev = "message"; data.setLength(0)
                    }
                    line.startsWith(":") -> Unit // ping
                    line.startsWith("id:") -> id = line.removePrefix("id:").trim().toLongOrNull()
                    line.startsWith("event:") -> ev = line.removePrefix("event:").trim()
                    line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").trimStart()) }
                }
            }
        }
    } catch (e: RpiError.NotFound) { throw Unsupported }

    companion object {
        private val ALERTS = mapOf("temp" to "Přehřívání", "cpu" to "Vysoké vytížení CPU", "ram" to "Málo paměti RAM")

        /** 82.5 → "82,5", 80.0 → "80". */
        private fun number(v: Double?): String = v?.let { String.format(I18n.locale, if (it % 1.0 == 0.0) "%.0f" else "%.1f", it) } ?: "?"

        /** "temp 82.5°C" → "teplota 82,5 °C". */
        private fun reason(s: String) = REASON.replace(s.replace("temp ", "teplota ")) { number(it.groupValues[1].toDoubleOrNull()) + " " + it.groupValues[2] }
        private val REASON = Regex("([\\d.]+) ?(°C|%)")

        /** ISO čas z Pi (místní, bez zóny) → epoch ms. */
        fun isoToMs(s: String): Long? = runCatching {
            java.time.LocalDateTime.parse(s.take(19)).atZone(PiTime.zone).toInstant().toEpochMilli()
        }.getOrNull()

        /** Doba od vynechaného krmení nerozhoduje, proto [RpiEvent.tsMs] = teď; „kdy“ je v textu. */
        private fun missedFeeding(key: String, type: String, d: kotlinx.serialization.json.JsonObject?, now: Long): RpiEvent {
            val n = d["count"].int ?: 1
            val at = runCatching { java.time.LocalDateTime.parse(d["last"].str.orEmpty()) }.getOrNull()
                ?.format(I18n.dayFormat())
            return RpiEvent(key, type, Category.FEEDER, true, if (n == 1) "Krmení se vynechalo" else "Vynechaná krmení: $n",
                listOfNotNull(at?.let { if (n == 1) it else "naposledy $it" }, "krmítko v tu dobu neběželo").joinToString(" · "), "fishfeeder", now)
        }

        /** Mapování serverové události na [RpiEvent] (NOTIFICATIONS §3). null = nezobrazovat (šum). */
        fun map(m: SseMessage, host: String, now: Long): RpiEvent? {
            val type = m.event.takeIf { it != "message" } ?: m.data["event"].str ?: return null
            val d = m.data["data"].obj ?: m.data.obj
            val key = "sse:$host:${m.id ?: (type + now)}"
            return when {
                type == "camera.motion" -> {
                    val at = d["timestamp"].str?.let(::isoToMs) ?: now
                    RpiEvent(key, type, Category.MOTION, true, "Pohyb zaznamenán", "Kamera · ${hhmm(at)} · klepni pro záznam",
                        "camera", at, "motion", deepLink = "camera@$at", imagePath = d["snapshot"].str)
                }
                type == "camera.clip_saved" -> {
                    val path = d["path"].str.orEmpty()
                    val at = CamFiles.parseTime(path.substringAfterLast('/')) ?: now
                    RpiEvent(key, type, Category.CLIP, false, "Záznam uložen", "${hhmm(at)} · ${d["reason"].str ?: "klip"}, " +
                        "${d["seconds"].str?.toDoubleOrNull()?.toInt() ?: "?"} s · klepni pro přehrání", "camera", at, deepLink = "camera@$at")
                }
                type == "camera.mode_changed" -> RpiEvent(key, type, Category.CAMERA_MODE, false, "Kamera: režim " + (if (d["mode"].str == "away") "Pryč" else "Doma"), "", "camera", now)
                type == "fishfeeder.fed" -> { val r = d["result"].str ?: "ok"
                    RpiEvent(key, type, Category.FEEDER, r != "ok", if (r == "ok") "Nakrmeno" else "Krmení: $r", "Zdroj: ${d["source"].str.orEmpty()}", "fishfeeder", now) }
                type == "fishfeeder.missed" -> missedFeeding(key, type, d, now)
                type == "module.status_changed" -> { val mod = d["module"].str ?: return null; val new = ModStatus.of(d["new"].str)
                    val change = "Stav: ${ModStatus.of(d["old"].str).label} → ${new.label}"
                    if (new == ModStatus.ERROR) RpiEvent(key, type, Category.MODULE_ERROR, true, "Modul ${Modules.title(mod)} skončil chybou", change, mod, now, "mod:$mod")
                    else RpiEvent(key, type, Category.MODULE_STATE, false, "Modul ${Modules.title(mod)}: ${new.label}", change, mod, now, "modstate:$mod") }
                type.startsWith("system.alert.") -> { val k = type.removePrefix("system.alert."); val unit = if (k == "temp") "°C" else "%"
                    RpiEvent(key, type, Category.LOAD, k == "temp", ALERTS[k] ?: "Zátěž: $k", "${number(d["value"].double)} $unit (práh ${number(d["threshold"].double)} $unit)", "utility", now, "load:$k") }
                type == "system.throttle_needed" -> RpiEvent(key, type, Category.LOAD, true, "Server je přetížený",
                    listOfNotNull(d["reasons"].strings().joinToString(", ", transform = ::reason).ifEmpty { null },
                        d["candidates"].strings().take(3).takeIf { it.isNotEmpty() }?.let { c -> "zvaž zastavení: " + c.joinToString { Modules.title(it) } }).joinToString(" · "),
                    "utility", now, "load:throttle")
                type == "storage.mounted" -> RpiEvent(key, type, Category.STORAGE, false, "Disk připojen", raw("${d["device"].str} → ${d["path"].str}"), "storage", now)
                type == "storage.unmounted" -> RpiEvent(key, type, Category.STORAGE, false, "Disk odpojen", raw(d["target"].str), "storage", now)
                type == "tunnel.started" -> RpiEvent(key, type, Category.TUNNEL, false, "Tunel běží", raw(d["url"].str), "tunnel", now)
                type == "automation.rule_fired" -> RpiEvent(key, type, Category.AUTOMATION, false, "Pravidlo: ${raw(d["name"].str)}", "", "automation", now)
                type == "smarthome.rule_fired" -> RpiEvent(key, type, Category.SMARTHOME, false, "Pravidlo: ${raw(d["rule"].str)}", raw("${d["entity"].str} = ${d["value"].str?.let { v -> v.toDoubleOrNull()?.let(::number) ?: v }}"), "smarthome", now)
                type == "cron.job_run" -> RpiEvent(key, type, Category.CRON, false, "Úloha spuštěna", raw(d["job"].str ?: d["job"].toString()), "utility", now)
                else -> null
            }
        }
    }
}
