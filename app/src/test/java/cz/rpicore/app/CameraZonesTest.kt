package cz.rpicore.app

import cz.rpicore.app.core.json.toJsonElement
import cz.rpicore.app.ui.screens.ControlPump
import cz.rpicore.app.ui.screens.Zone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class CameraZonesTest {
    @Test fun strokeBecomesSmallPolygon() {
        val circle = (0 until 200).map { val a = it / 200.0 * 6.283; Zone.Pt((0.5 + 0.3 * cos(a)).toFloat(), (0.5 + 0.3 * sin(a)).toFloat()) }
        val s = Zone.shape(circle)!!
        assertTrue("${s.size}", s.size in 8..60)
        assertNull(Zone.shape(listOf(Zone.Pt(.1f, .1f), Zone.Pt(.11f, .1f), Zone.Pt(.11f, .11f))))
        assertNull(Zone.shape(emptyList()))
    }

    @Test fun zonesSurviveJson() {
        val z = listOf(Zone(true, listOf(Zone.Pt(0f, 0f), Zone.Pt(1f, 0f), Zone.Pt(.5f, .5f))), Zone(false, listOf(Zone.Pt(0f, 0f), Zone.Pt(1f, 0f), Zone.Pt(1f, 1f))))
        assertEquals(z, Zone.parse(z.map { it.toMap() }.toJsonElement()))
        assertTrue(Zone.parse(listOf(mapOf("mode" to "watch"), "x").toJsonElement()).isEmpty())
        assertTrue(Zone.parse(null).isEmpty())
    }

    @Test fun pumpMergesWaitingChangesAndNeverLosesASave() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val sent = mutableListOf<Pair<Map<String, Any?>, Boolean>>()
        val p = ControlPump(this, { v, s -> sent += v to s; if (sent.size == 1) gate.await(); emptySet() }, {})
        p.push(mapOf("exposure" to 1), false); yield()
        p.push(mapOf("exposure" to 2), false)
        p.push(mapOf("exposure" to 3), true)
        p.push(mapOf("brightness" to 5), false)
        gate.complete(Unit)
        repeat(5) { yield() }
        assertEquals(listOf(mapOf("exposure" to 1) to false, mapOf("exposure" to 3, "brightness" to 5) to true), sent)
    }
}
