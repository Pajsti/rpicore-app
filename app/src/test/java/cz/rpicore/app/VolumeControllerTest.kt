package cz.rpicore.app

import cz.rpicore.app.service.media.VolumeController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VolumeControllerTest {
    @Test fun burstOfKeyPressesIsCoalesced() = runTest {
        val sent = mutableListOf<Int>()
        val scope = TestScope(testScheduler)
        val vc = VolumeController(scope, 120, { testScheduler.currentTime }) { sent += it }
        vc.reset(50)
        repeat(10) { vc.adjust(5); advanceTimeBy(20) }
        scope.advanceUntilIdle()
        assertEquals(100, vc.volume.value)
        assertEquals(100, sent.last())
        assertTrue("odesláno ${sent.size}×", sent.size <= 3)
        scope.cancel()
    }
    @Test fun serverValueIgnoredRightAfterLocalChange() = runTest {
        val scope = TestScope(testScheduler)
        val vc = VolumeController(scope, 120, { testScheduler.currentTime }) { }
        vc.reset(30)
        vc.set(60)
        scope.advanceTimeBy(500)
        assertEquals(60, vc.onServerValue(30))   // stará hodnota z pollingu nesmí „cuknout“ posuvníkem
        scope.advanceTimeBy(VolumeController.ANTI_FLICKER_MS + 100)
        assertEquals(45, vc.onServerValue(45))
        scope.cancel()
    }
    @Test fun volumeThatCannotBeSentGoesBack() = runTest {
        val scope = TestScope(testScheduler)
        val vc = VolumeController(scope, 120, { testScheduler.currentTime }) { throw java.io.IOException("bez spojení") }
        vc.reset(30)
        vc.set(60)
        scope.advanceTimeBy(3_000)
        assertEquals("zkouší se dál", 60, vc.volume.value)
        scope.advanceTimeBy(20_000)
        assertEquals(30, vc.volume.value)
        assertEquals(45, vc.onServerValue(45))   // a dál zase platí, co je na serveru
        scope.cancel()
    }
}
