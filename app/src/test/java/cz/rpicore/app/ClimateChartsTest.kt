package cz.rpicore.app

import cz.rpicore.app.ui.components.ClimPoint
import cz.rpicore.app.ui.components.nearestPoint
import org.junit.Assert.*
import org.junit.Test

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
    }
}
