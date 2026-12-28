package cz.rpicore.app.service.events

import cz.rpicore.app.core.data.AppSettings
import java.util.Calendar

/** Kategorie oznámení (NOTIFICATIONS §3, §4). */
enum class Category(val id: String, val title: String, val desc: String, val defaultEnabled: Boolean, val module: String?) {
    MOTION("motion", "Kamera – pohyb", "Pohyb zaznamenaný v režimu Pryč", true, "camera"),
    CLIP("clip", "Kamera – klipy a nahrávání", "Uložený klip, probíhající nahrávání", true, "camera"),
    CAMERA_MODE("camera_mode", "Kamera – změna režimu", "Přepnutí Doma/Pryč", false, "camera"),
    FEEDER("feeder", "Krmítko", "Průběh krmení (Live Update), výsledek, chyby", true, "fishfeeder"),
    MODULE_ERROR("module_error", "Chyby modulů", "Modul přešel do stavu chyba", true, null),
    MODULE_STATE("module_state", "Stav modulů", "Spuštění/zastavení modulů", false, null),
    LOAD("load", "Zátěž systému", "Vysoká teplota, CPU, RAM", true, "utility"),
    SERVER("server", "Stav serveru", "Výpadek, obnovení, restart, nutné přihlášení", true, null),
    ENDPOINT("endpoint", "Přepnutí připojení", "Lokální ⇄ Tailscale", false, null),
    STORAGE("storage", "Úložiště", "Připojení/odpojení disků", true, "storage"),
    TUNNEL("tunnel", "Tunel", "Nová veřejná URL", true, "tunnel"),
    AUTOMATION("automation", "Automatizace", "Spuštěná pravidla", false, "automation"),
    SMARTHOME("smarthome", "Chytrá domácnost", "Spuštěná pravidla", false, "smarthome"),
    CRON("cron", "Plánované úlohy", "Spuštění cron úloh", false, "utility");

    companion object { fun byId(id: String) = entries.firstOrNull { it.id == id } }
}

data class RpiEvent(
    /** Idempotentní klíč (NOTIFICATIONS §6.1) – stejná událost se zpracuje nejvýše jednou. */
    val key: String,
    val type: String,
    val category: Category,
    val important: Boolean,
    val title: String,
    val text: String,
    val module: String? = null,
    val tsMs: Long = System.currentTimeMillis(),
    /** Slučování: události se stejnou skupinou aktualizují jedno oznámení („Pohyb – 5×“). */
    val mergeGroup: String? = null,
    val deepLink: String? = null,
    /** Cesta k obrázku na serveru (snímek pohybu) – stáhne se do oznámení. */
    val imagePath: String? = null,
)

sealed interface Decision {
    data class Show(val count: Int) : Decision
    data class Suppress(val reason: String, val keepInHistory: Boolean = true) : Decision
}

/**
 * Pravidla zobrazení (NOTIFICATIONS §6): dedup, stáří, kategorie, moduly, „jen důležité“, tiché hodiny,
 * cooldown/slučování pohybu, cooldown alertů, flapping modulů. Bez Android závislostí → unit testy.
 */
class NotificationPolicy(private val clock: () -> Long = System::currentTimeMillis) {
    private val seen = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 1000
    }
    private val lastShownByGroup = HashMap<String, Long>()
    private val mergeCount = HashMap<String, Int>()
    private val mutedUntil = HashMap<String, Long>()
    /** Co přišlo naposledy a odkud (true = push ze serveru, false = porovnání stavů). */
    private val lastSource = HashMap<String, Pair<Boolean, Long>>()

    fun muteCategory(cat: Category, untilMs: Long) { mutedUntil[cat.id] = untilMs }

    fun preloadSeen(keys: Collection<String>) { keys.forEach { seen[it] = 0 } }

    @Synchronized
    fun decide(e: RpiEvent, s: AppSettings): Decision {
        val now = clock()
        if (seen.containsKey(e.key)) return Decision.Suppress("duplicita", keepInHistory = false)
        seen[e.key] = now
        // Když se spojení zrovna přeruší, tutéž změnu ohlásí push i porovnání stavů.
        val push = e.key.startsWith("sse:"); val what = "${e.type} ${e.title}"
        lastSource[what]?.let { (p, at) -> if (p != push && now - at < FLAP_MS) return Decision.Suppress("duplicita", keepInHistory = false) }
        lastSource[what] = push to now
        if (now - e.tsMs > MAX_AGE_MS) return Decision.Suppress("stará událost")
        if (!s.notificationsEnabled) return Decision.Suppress("oznámení vypnuta")
        if (!isEnabled(e.category, s)) return Decision.Suppress("kategorie vypnuta")
        if (e.module != null && e.module in s.mutedModules) return Decision.Suppress("modul ztlumen")
        if ((mutedUntil[e.category.id] ?: 0) > now) return Decision.Suppress("dočasně ztlumeno")
        if (s.onlyImportant && !e.important) return Decision.Suppress("jen důležité")
        if (s.quietHoursEnabled && !e.important && inQuietHours(now, s.quietFromMin, s.quietToMin)) return Decision.Suppress("tiché hodiny")

        val group = e.mergeGroup ?: return Decision.Show(1)
        val cooldown = when (e.category) {
            Category.MOTION -> s.motionCooldownSec * 1000L
            Category.LOAD -> s.alertCooldownMin * 60_000L
            Category.MODULE_ERROR, Category.MODULE_STATE -> FLAP_MS
            else -> 0L
        }
        val last = lastShownByGroup[group]
        return if (last != null && now - last < cooldown) {
            if (e.category == Category.MOTION) {
                // Slučování: aktualizovat stejné oznámení s počtem, ale nespouštět znovu zvuk.
                val n = (mergeCount[group] ?: 1) + 1
                mergeCount[group] = n
                Decision.Show(n)
            } else Decision.Suppress("cooldown")
        } else {
            lastShownByGroup[group] = now
            mergeCount[group] = 1
            Decision.Show(1)
        }
    }

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L
        const val FLAP_MS = 30_000L

        /** Kategorie vypnuté ve výchozím stavu se zapínají uložením do „disabled“ s prefixem „+“. */
        fun enabledOverrides(s: AppSettings) = s.disabledCategories.filter { it.startsWith("+") }.map { it.drop(1) }.toSet()

        fun isEnabled(cat: Category, s: AppSettings): Boolean =
            if (cat.defaultEnabled) cat.id !in s.disabledCategories else cat.id in enabledOverrides(s)

        fun setEnabled(cat: Category, s: AppSettings, on: Boolean): Set<String> {
            val d = s.disabledCategories.toMutableSet()
            if (cat.defaultEnabled) { if (on) d.remove(cat.id) else d.add(cat.id) }
            else { if (on) d.add("+" + cat.id) else d.remove("+" + cat.id) }
            return d
        }

        fun inQuietHours(nowMs: Long, fromMin: Int, toMin: Int): Boolean {
            val c = Calendar.getInstance().apply { timeInMillis = nowMs }
            val m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
            return if (fromMin <= toMin) m in fromMin until toMin else m >= fromMin || m < toMin
        }
    }
}
