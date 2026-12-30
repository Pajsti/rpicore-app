package cz.rpicore.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import cz.rpicore.app.ui.components.Zoom
import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    private fun zoom(w: Float, h: Float) = Zoom().apply { aspect = 4 / 3f; resize(Size(w, h)) }
    private fun near(x: Float, y: Float, o: Offset) { assertEquals(x, o.x, .01f); assertEquals(y, o.y, .01f) }

    @Test fun placeUnderTheFingersStaysThere() {
        val z = zoom(400f, 300f)
        z.change(2f, Offset(300f, 100f))
        assertEquals(2f, z.scale)
        near(-100f, 50f, z.offset)
        z.change(1.5f, Offset(300f, 100f))
        near(-200f, 100f, z.offset)
        z.change(1f, Offset(10f, 10f), pan = Offset(30f, -20f))
        near(-170f, 80f, z.offset)
    }

    @Test fun edgeOfThePictureStopsAtTheEdge() {
        val z = zoom(400f, 300f)
        z.change(1f, Offset(200f, 150f), pan = Offset(90f, 90f))
        near(0f, 0f, z.offset)                                    // nepřiblížený se neposouvá
        z.change(2f, Offset(200f, 150f), pan = Offset(5000f, -5000f))
        near(200f, -150f, z.offset)
        z.change(.75f, Offset(200f, 150f))                         // při oddálení se okraj také neukáže
        near(100f, -75f, z.offset)
        z.change(.01f, Offset(200f, 150f))
        assertEquals(1f, z.scale); near(0f, 0f, z.offset)
        z.change(99f, Offset(200f, 150f))
        assertEquals(Zoom.MAX, z.scale)
    }

    /** Telefon na výšku: obraz 400 × 300 je uprostřed plochy 400 × 900. */
    @Test fun blackBordersDontCountAsPicture() {
        val z = zoom(400f, 900f)
        z.change(2f, Offset(200f, 450f), pan = Offset(5000f, 5000f))
        near(200f, 0f, z.offset)
        z.change(2f, Offset(200f, 450f), pan = Offset(0f, 5000f))
        near(400f, 150f, z.offset)
        z.resize(Size(1800f, 900f))                                // otočení: obraz je teď 1200 × 900
        near(400f, 150f, z.offset)
        z.resize(Size(400f, 900f)); z.change(.5f, Offset(200f, 450f)); z.resize(Size(3000f, 400f))
        assertEquals(0f, z.offset.x, .01f)                         // vejde se celý, tak je zase uprostřed
    }

    @Test fun doubleTapZoomsAndReturns() {
        val z = zoom(400f, 300f)
        z.toggle(Offset(0f, 0f))
        assertEquals(3f, z.scale); near(400f, 300f, z.offset)
        z.toggle(Offset(123f, 45f))
        assertEquals(1f, z.scale); near(0f, 0f, z.offset)
    }
}
