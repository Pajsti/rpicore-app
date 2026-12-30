package cz.rpicore.app

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.model.CameraLive
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.Decision
import cz.rpicore.app.service.events.NotificationPolicy
import cz.rpicore.app.service.events.RpiEvent
import cz.rpicore.app.service.events.SseEventSource
import cz.rpicore.app.service.events.StatusDiff
import cz.rpicore.app.ui.screens.fmtDate
import cz.rpicore.app.ui.screens.fmtWhen
import cz.rpicore.app.ui.screens.plural
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the server reports with its own names is shown in words, the same as in the panel. */
class WalkthroughTest {
    @After fun reset() { I18n.lang = "cs" }

    private fun status(json: String) = Status.parse(RpiJson.parseToJsonElement(json), 1_000)
    private fun event(type: String, data: String) = SseEventSource.map(SseEventSource.SseMessage(1, type, RpiJson.parseToJsonElement(data)), "h", 0)!!
    private fun shown(s: String) = I18n.plain(I18n.tr(s))

    @Test fun eventsUseWords() {
        val stopped = event("module.status_changed", """{"module":"smarthome","old":"running","new":"stopped"}""")
        assertEquals("Modul Chytrá domácnost: zastaveno" to "Stav: běží → zastaveno", stopped.title to stopped.text)
        val broken = event("module.status_changed", """{"module":"fishfeeder","old":"running","new":"error"}""")
        assertEquals("Modul Krmítko skončil chybou" to "Stav: běží → chyba", broken.title to broken.text)
        val hot = event("system.alert.temp", """{"value":82.5,"threshold":80.0}""")
        assertEquals("Přehřívání" to "82,5 °C (práh 80 °C)", hot.title to hot.text)
        val busy = event("system.throttle_needed", """{"reasons":["temp 82.5°C","CPU 95.0%"],"candidates":["media","network","dev","tunnel"]}""")
        assertEquals("teplota 82,5 °C, CPU 95 % · zvaž zastavení: Média, Síť, Vývoj", busy.text)
        I18n.lang = "en"
        assertEquals("Module Smart home: stopped" to "State: running → stopped", shown(stopped.title) to shown(stopped.text))
        assertEquals("temperature 82,5 °C, CPU 95 % · consider stopping: Media, Network, Development", shown(busy.text))
    }

    @Test fun highLoadIsInWords() {
        val calm = status("""{"modules":{},"advice":{"status":"ok","issues":[],"candidates":[]}}""")
        val hot = status("""{"modules":{},"stats":{"cpu_temp":81.24},"advice":{"status":"stressed","issues":["overheating","high RAM"],"candidates":[{"module":"camera","cpu_percent":40}]}}""")
        assertEquals("přehřívání, málo paměti RAM", hot.advice.reasons.joinToString(", "))
        val e = StatusDiff.events(calm, hot, 60_000).first { it.important }
        assertEquals("Přehřívání", e.title)
        assertEquals("Teplota CPU 81,2 °C · nejnáročnější: Kamera", e.text)
    }

    @Test fun cameraWithoutPictureSaysWhy() {
        fun problem(json: String) = CameraLive.parse(RpiJson.parseToJsonElement(json))?.problem
        assertNull(problem("""{"mode":"away","is_recording":false,"frame_age_s":0.2}"""))
        assertEquals("Režim Doma – kamera je neaktivní.", problem("""{"mode":"home","is_recording":false,"frame_age_s":null}"""))
        assertEquals("Čekám na obraz…", problem("""{"mode":"away","is_recording":false,"frame_age_s":null}"""))
        assertEquals("Kamera teď neposílá obraz", problem("""{"mode":"away","is_recording":true,"frame_age_s":42.0}"""))
        val gone = "Kamera /dev/video0 není připojená"
        assertEquals(gone, problem("""{"mode":"away","is_recording":false,"frame_age_s":null,"problem":"$gone"}"""))
        assertNull(status("""{"modules":{},"camera":null}""").camera)
        I18n.lang = "en"
        assertEquals("Camera /dev/video0 isn't connected", shown(gone))
    }

    @Test fun oneChangeFromTwoSources() {
        var t = 1_800_000_000_000L
        val p = NotificationPolicy { t }
        fun decide(key: String) = p.decide(RpiEvent(key, "module.status_changed", Category.MODULE_STATE, false, "Modul Síť: zastaveno", "", "network", t), AppSettings(notificationsEnabled = true))
        val new = Decision.Suppress("kategorie vypnuta"); val twin = Decision.Suppress("duplicita", keepInHistory = false)
        assertEquals(new, decide("sse:h:1")); assertEquals(twin, decide("mod:h:network:1"))
        assertEquals("it stopped once more", new, decide("sse:h:2"))
        t += 60_000
        assertEquals(new, decide("mod:h:network:2"))
    }

    @Test fun brokenConfigIsReported() {
        assertEquals("/x/config.yaml.broken-1", status("""{"modules":{},"config_broken":"/x/config.yaml.broken-1"}""").configBroken)
        assertNull(status("""{"modules":{},"config_broken":null}""").configBroken)
    }

    @Test fun wordsNumbersAndRights() {
        assertEquals(listOf("0 událostí", "1 událost", "3 události", "5 událostí"), listOf(0, 1, 3, 5).map { plural(it, "událost", "události", "událostí") })
        assertEquals("28. 12. 2026 17:17", fmtDate("2026-12-28 17:17:05"))
        assertEquals("28. 12. 2026 17:17", fmtDate("2026-12-28T17:17:05"))
        assertEquals("—", fmtDate(""))
        assertEquals("3. 2. 7:05", fmtWhen("2020-02-03T07:05:00"))
        assertEquals("Nemáš oprávnění: Režim kamery Doma / Pryč", RpiError.Forbidden("motion").message)
        I18n.lang = "en"
        assertEquals("28 Dec 2026, 17:17", fmtDate("2026-12-28T17:17:05"))
        assertEquals("3 Feb 7:05", shown(fmtWhen("2020-02-03T07:05:00")))
        assertEquals("Module Network: stopped", shown("Modul Síť: zastaveno"))
        assertEquals("1 event · 3 events", shown("1 událost · 3 události"))
    }
}
