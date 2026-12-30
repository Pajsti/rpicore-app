package cz.rpicore.app

import cz.rpicore.app.ui.components.ClimPoint
import cz.rpicore.app.ui.components.climLength
import cz.rpicore.app.ui.components.climLengths
import cz.rpicore.app.ui.components.climWindow
import cz.rpicore.app.ui.components.historyTicks
import cz.rpicore.app.ui.components.nearestPoint
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ClimateChartsTest {
    private val pts = listOf(1000L, 1300L, 1600L, 9000L).map { ClimPoint(it, listOf(20.5, 53.0, 977.0)) }

    @Test fun picksTheClosestMeasurement() {
        assertEquals(1300L, nearestPoint(pts, 1420)?.ts)
        assertEquals(1600L, nearestPoint(pts, 1460)?.ts)
        assertEquals(1000L, nearestPoint(pts, 0)?.ts)
    }

    @Test fun nothingWhereNothingWasMeasured() {
        assertNull(nearestPoint(pts, 5000))
        assertEquals(1600L, nearestPoint(pts, 2800)?.ts)
        assertNull(nearestPoint(pts, 2801))
        assertNull(nearestPoint(emptyList(), 1000))
        assertEquals(9000L, nearestPoint(pts, 5400, step = 3600)?.ts)        // one point stands for an hour
    }

    private val day = 86_400L
    private val now = 1_800_000_000L

    @Test fun windowMovesOverTheWholeHistory() {
        val from = now - 10 * day
        val live = climWindow(from, now, 48, null)
        assertEquals(now, live.t1); assertEquals(2 * day, live.len); assertEquals((8 * day / 300).toInt(), live.steps)
        assertNull(live.end(now - 100))
        val back = climWindow(from, now, 48, live.end(from))                  // dragged all the way to the left
        assertEquals(from, back.t0); assertEquals(from + 2 * day, back.t1)
        assertEquals(from..from + 4 * day, back.load)
    }

    @Test fun shortHistory() {
        val w = climWindow(now - 7200, now, 72, null)
        assertEquals(7200L, w.len); assertEquals(0, w.steps)
        assertEquals(listOf(0), climLengths(now - 7200, now))
        assertEquals(3600L, climWindow(now, now, 72, null).len)               // nothing measured yet
        assertEquals(listOf(3, 6, 12, 24, 48, 0), climLengths(now - 3 * day, now))
        assertEquals("7 dní", climLength(168)); assertEquals("2 dny", climLength(48))
    }

    @Test fun axisLabels() {
        val zone = ZoneId.of("Europe/Prague")
        fun at(d: Int, h: Int = 0, m: Int = 0) = ZonedDateTime.of(2026, 10, d, h, m, 0, 0, zone).toEpochSecond()
        assertEquals(listOf(at(5, 12) to false, at(6) to true, at(6, 12) to false), historyTicks(at(5, 7, 30), at(6, 18), 4, zone))
        val days = historyTicks(at(1, 5), at(29, 5), 5, zone)                 // the clock changes on the 25th
        assertEquals(4, days.size); assertTrue(days.all { (t, d) -> d && ZonedDateTime.ofInstant(java.time.Instant.ofEpochSecond(t), zone).hour == 0 })
        assertTrue(historyTicks(at(2, 5), at(30, 5), 5, zone).containsAll(days.drop(1)))     // they stay where they were
        for (h in listOf(3, 6, 12, 24, 48, 72, 168, 336, 720, 2160, 4380, 8760)) assertTrue("$h h", historyTicks(at(1, 5), at(1, 5) + h * 3600L, 5, zone).size in 1..6)
    }
}
