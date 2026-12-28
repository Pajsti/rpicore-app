package cz.rpicore.wear.tile

import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.model.MediaState
import cz.rpicore.wear.Glance
import cz.rpicore.wear.WatchApp
import cz.rpicore.wear.ui.fmt0
import cz.rpicore.wear.ui.fmt1
import cz.rpicore.wear.ui.fmtWhen

/** Přehled: klima, příští krmení a co hraje; klepnutí otevře appku. */
class RpicoreTileService : RpiTile() {
    override suspend fun content(note: String?): LayoutElement {
        val s = Glance.status(WatchApp.graph)
        if (s == null) return column(text("RPIcore", 14f, ACCENT, bold = true), spacer(), text("Server nedostupný", 14f, MUTED), spacer(8f),
            button(load("refresh"), "refresh", 40f, desc = "Obnovit"))
        val c = s.climate?.takeIf { it.hasData }
        return column(
            text("RPIcore", 14f, ACCENT, bold = true), spacer(),
            if (c != null) text("${fmt1(c.temperature)} °C", 32f, bold = true) else text(raw(s.host.hostname), 20f, bold = true),
            c?.let { text(listOfNotNull(it.humidity?.let { h -> "${fmt0(h)} %" }, it.pressureSea?.let { p -> "${fmt0(p)} hPa" }).joinToString(" · "), 14f, MUTED) },
            spacer(8f),
            s.feeder?.let { f -> text(if (f.feeding) "Krmí se…" else "Krmení " + (f.nextFeed?.let { fmtWhen(it) } ?: "ručně"), 14f) },
            s.media?.takeIf { it.active }?.let { m -> text((if (m.playing) "▶ " else "❚❚ ") + raw(m.title.ifBlank { m.artist }.take(26)), 13f, MUTED) },
            click = open(null),
        )
    }
}

/** Média: co hraje + předchozí / pauza / další a hlasitost. */
class MediaTileService : RpiTile() {
    override val freshnessMs = 5 * 60_000L

    /** Co hraje. Po delší době se ptá serveru: podle toho se ovládá MPD, nebo Spotify, a pauza, nebo přehrávání. */
    private suspend fun playing(maxAgeMs: Long): MediaState? {
        val g = WatchApp.graph
        val known = g.server.status.value?.takeIf { System.currentTimeMillis() - it.fetchedAtMs < maxAgeMs }
        return (known ?: Glance.status(g) ?: throw IllegalStateException("Server nedostupný")).media
    }

    override suspend fun act(id: String) {
        val g = WatchApp.graph
        val m = playing(if (id.startsWith("vol")) 0 else 15_000)
        when (id) {
            "pp" -> g.api.playPauseFor(m)
            "prev" -> g.api.prevFor(m)
            "next" -> g.api.nextFor(m)
            "vol+", "vol-" -> {
                val v = m?.volume?.takeIf { it >= 0 } ?: return
                g.api.setVolume(v + if (id == "vol+") 5 else -5)
            }
        }
        kotlinx.coroutines.delay(400)
    }

    override suspend fun content(note: String?): LayoutElement {
        val m = Glance.status(WatchApp.graph)?.media
        return column(
            text(m?.title?.ifBlank { null }?.let { raw(it) } ?: if (m?.active == true) "Bez názvu" else "Nic nehraje", 16f, bold = true),
            text(listOfNotNull(m?.artist?.ifBlank { null }?.let { raw(it) }, if (m?.radio == true) "rádio" else null).joinToString(" · ").ifBlank { " " }, 13f, MUTED),
            spacer(8f),
            row(button(load("prev"), "prev", 40f, desc = "Předchozí"),
                button(load("pp"), if (m?.playing == true) "pause" else "play", 54f, bg = ACCENT_BG, desc = "Přehrát / pauza"),
                button(load("next"), "next", 40f, desc = "Další")),
            spacer(6f),
            row(button(load("vol-"), "minus", 34f, desc = "Tišeji"),
                text(m?.volume?.takeIf { it >= 0 }?.let { "$it %" } ?: "–", 13f, MUTED),
                button(load("vol+"), "plus", 34f, desc = "Hlasitěji")),
            error(note),
            click = open("media"),
        )
    }
}

/** Klima z čidla BME280. */
class ClimateTileService : RpiTile() {
    override suspend fun content(note: String?): LayoutElement {
        val c = Glance.status(WatchApp.graph)?.climate?.takeIf { it.hasData }
            ?: return column(text("Klima", 14f, ACCENT, bold = true), spacer(), text("Bez dat", 14f, MUTED), click = open("climate"))
        fun tr(v: Double?, u: String) = v?.let { (if (it > 0.05) "↑" else if (it < -0.05) "↓" else "→") + " " + fmt1(kotlin.math.abs(it)) + " $u/h" }
        return column(
            text("Doma", 14f, ACCENT, bold = true), spacer(4f),
            text("${fmt1(c.temperature)} °C", 36f, bold = true),
            tr(c.trendT, "°C")?.let { text(it, 12f, MUTED) },
            spacer(6f),
            text(listOfNotNull(c.humidity?.let { "${fmt0(it)} % vlhkost" }).joinToString(), 14f),
            c.pressureSea?.let { text("${fmt0(it)} hPa", 14f, MUTED) },
            if (c.tempMin != null && c.tempMax != null) text("${fmt1(c.tempMin)} – ${fmt1(c.tempMax)} °C", 12f, MUTED) else null,
            click = open("climate"),
        )
    }
}

/** Krmítko: příští a poslední krmení; krmení se potvrzuje v appce (dlaždice nekrmí sama). */
class FeederTileService : RpiTile() {
    override suspend fun content(note: String?): LayoutElement {
        val f = Glance.status(WatchApp.graph)?.feeder
        return column(
            button(open("feeder"), "fish", 36f, bg = 0x00000000, tint = ACCENT, desc = "Krmítko"),
            text("Krmítko", 14f, ACCENT, bold = true), spacer(4f),
            when {
                f == null -> text("Nedostupné", 14f, MUTED)
                f.feeding -> text("Krmí se… ${f.progress.first}/${f.progress.second}", 16f, bold = true)
                else -> text(f.nextFeed?.let { fmtWhen(it) } ?: "jen ručně", 18f, bold = true)
            },
            f?.lastFeed?.let { text("naposledy " + fmtWhen(it.ts) + if (it.result != "ok") " ✗" else "", 12f, MUTED) },
            spacer(8f),
            chip("Nakrmit…", open("feeder")),
        )
    }
}

/** WLED: zapnout/vypnout, jas a pár barev. */
class WledTileService : RpiTile() {
    override suspend fun act(id: String) {
        val w = WatchApp.graph.wled
        val body: Map<String, Any?> = when {
            id == "on" -> mapOf("on" to "t")
            id == "bri+" -> mapOf("bri" to "~40", "on" to true)
            id == "bri-" -> mapOf("bri" to "~-40")
            id.startsWith("c:") -> {
                val rgb = id.removePrefix("c:").split(',').map { it.toInt() }
                mapOf("on" to true, "seg" to listOf(mapOf("col" to listOf(rgb), "fx" to 0)))
            }
            else -> return
        }
        w.post("/json/state", cz.rpicore.app.core.json.jsonObjectOf(*body.toList().toTypedArray()))
    }

    override suspend fun content(note: String?): LayoutElement {
        val st = runCatching { WatchApp.graph.wled.get("/json/state") }.getOrNull()
        val on = (st as? kotlinx.serialization.json.JsonObject)?.get("on")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" }
        val bri = (st as? kotlinx.serialization.json.JsonObject)?.get("bri")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() }
        val colors = listOf(listOf(255, 170, 90), listOf(255, 0, 0), listOf(0, 255, 0), listOf(0, 60, 255), listOf(140, 0, 255))
        return column(
            text("WLED", 14f, ACCENT, bold = true),
            text(when (on) { null -> "nedostupné"; true -> "zapnuto · ${bri?.let { it * 100 / 255 } ?: "–"} %"; false -> "vypnuto" }, 13f, MUTED),
            spacer(6f),
            row(button(load("bri-"), "minus", 36f, desc = "Méně jasu"),
                button(load("on"), "power", 50f, bg = if (on == true) ACCENT_BG else BTN, desc = "Zapnout / vypnout"),
                button(load("bri+"), "plus", 36f, desc = "Více jasu")),
            spacer(8f),
            row(*colors.map { c ->
                button(load("c:" + c.joinToString(",")), null, 26f, bg = (0xFF shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2], desc = "Barva")
            }.toTypedArray(), gap = 5f),
            error(note),
        )
    }
}
