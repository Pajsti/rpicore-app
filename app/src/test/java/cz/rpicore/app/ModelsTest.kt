package cz.rpicore.app

import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.*
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.StatusDiff
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.*
import org.junit.Test

fun fixture(name: String): JsonElement =
    RpiJson.parseToJsonElement(ModelsTest::class.java.getResource("/fixtures/$name")!!.readText())

class ModelsTest {
    @Test fun parsesRealStatus() {
        val s = Status.parse(fixture("status.json"))
        assertTrue(s.modules.isNotEmpty())
        assertTrue(s.host.hostname.isNotBlank())
        assertNotNull(s.stats.cpuPercent)
        assertEquals(ModStatus.STOPPED, s.module("camera").status)
        assertEquals(ModStatus.NOT_LOADED, s.module("neexistuje").status)
        assertTrue(s.modules.getValue("camera").autoStart)
    }
    @Test fun parsesFeederStateWithNullStart() {
        val f = FeederState.parse(fixture("fishfeeder.get_state.json")["result"])!!
        assertNull(f.feedStarted)
        assertEquals("cycle", f.scheduleMode)
        assertEquals(6, f.cycleDays.size)
        assertEquals(17, f.relayPin)
        assertTrue(f.relayActiveHigh)
        assertEquals("ok", f.lastFeed?.result)
    }
    @Test fun feedStartedIsEpochSeconds() {
        val f = FeederState.parse(RpiJson.parseToJsonElement("""{"feeding":true,"progress":[1,2],"feed_started":1796300000.5,"duration_s":34}"""))!!
        assertEquals(1796300000.5, f.feedStarted!!, 0.001)
        assertEquals(1 to 2, f.progress)
    }
    @Test fun mpdNumbersAsStrings() {
        val q = fixture("media.queue_list.json")["result"]["items"].objects()
        assertTrue(q.isNotEmpty())
        assertEquals(203.31, q[0]["duration"].double!!, 0.01)
        val m = MediaState.parse(RpiJson.parseToJsonElement("""{"state":"play","elapsed":"10.5","duration":"100","volume":"40","title":"A"}"""), 1000)!!
        assertEquals(40, m.volume)
        assertEquals(12.5, m.elapsedAt(3000)!!, 0.001)
        assertEquals(100.0, m.elapsedAt(1_000_000)!!, 0.001)
    }
    @Test fun statusDiffDetectsModuleError() {
        val prev = Status.parse(fixture("status.json"))
        val name = prev.modules.entries.first { it.value.status == ModStatus.RUNNING }.key
        val cur = prev.copy(modules = prev.modules + (name to prev.modules.getValue(name).copy(status = ModStatus.ERROR)))
        val ev = StatusDiff.events(prev, cur)
        assertTrue(ev.any { it.category == Category.MODULE_ERROR && it.module == name })
        assertTrue(StatusDiff.events(null, cur).isEmpty())
        assertTrue(StatusDiff.events(prev, prev).isEmpty())
    }
    @Test fun motionEventOnlyOnIncrease() {
        assertNull(StatusDiff.motion(null, 5, "pi", 0))
        assertNull(StatusDiff.motion(5, 5, "pi", 0))
        assertNotNull(StatusDiff.motion(5, 7, "pi", 0))
    }

    @Test fun parsesClimate() {
        val st = Status.parse(RpiJson.parseToJsonElement("""{"modules":{},"climate":{"enabled":true,"model":"BME280","ts":1733356800.5,
            "temperature":23.6,"humidity":41.4,"pressure":990.7,"temp_min":22.1,"temp_max":24.0,"span_h":3.5,
            "trend":{"temperature":0.4,"humidity":null,"pressure":-1.8}}}"""))
        val c = st.climate!!
        assertTrue(c.hasData)
        assertEquals(990.7, c.pressure!!, 0.01)
        assertEquals(-1.8, c.trendP!!, 0.01)
        assertNull(c.trendH)
        assertNull(Status.parse(RpiJson.parseToJsonElement("""{"modules":{}}""")).climate)
        assertNull(Climate.parse(RpiJson.parseToJsonElement("""{"enabled":false}""")))
        assertFalse(Climate.parse(RpiJson.parseToJsonElement("""{"enabled":true,"error":"Errno 121"}"""))!!.hasData)
    }
}
