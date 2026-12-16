package cz.rpicore.app

import cz.rpicore.app.service.media.VolumeSteps
import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeStepsTest {
    @Test fun step5Has20Levels() {
        val s = VolumeSteps(5)
        assertEquals(20, s.levels)
        assertEquals(0, s.toLevel(0)); assertEquals(20, s.toLevel(100))
        assertEquals(9, s.toLevel(47)); assertEquals(10, s.toLevel(48))   // nejbližší dílek
        assertEquals(50, s.toPercent(10)); assertEquals(100, s.toPercent(25))
    }

    @Test fun nonDividingStepEndsAt100() {
        val s = VolumeSteps(3)
        assertEquals(34, s.levels)
        assertEquals(99, s.toPercent(33)); assertEquals(100, s.toPercent(34))
        assertEquals(34, s.toLevel(100))
    }

    @Test fun onePressMovesExactlyOneStep() {
        val s = VolumeSteps(5)
        var pct = 0
        repeat(4) { pct = s.toPercent(s.toLevel(pct) + 1) }
        assertEquals(20, pct)
        pct = s.toPercent(s.toLevel(pct) - 1)
        assertEquals(15, pct)
    }
}
