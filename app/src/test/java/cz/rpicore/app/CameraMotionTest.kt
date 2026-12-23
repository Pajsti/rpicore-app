package cz.rpicore.app

import cz.rpicore.app.ui.screens.MotionMap
import cz.rpicore.app.ui.screens.MotionScan
import cz.rpicore.app.ui.screens.Zone
import org.junit.Assert.*
import org.junit.Test
import java.util.BitSet

class CameraMotionTest {
    private val w = MotionMap.W
    private val gh = MotionMap.gridHeight(640, 480)

    private fun lcg(seed: Int): IntArray { var x = seed; return IntArray(w * gh) { x = (x * 1103515245 + 12345) and 0x7fffffff; x shr 16 and 0xff } }
    private val ref = lcg(1).map { 60 + it % 120 }.toIntArray()
    private val noise = lcg(2).map { it % 5 - 2 }

    /** Šum + posun jasu celého obrazu + jedno místo (buňky 24..43 × 8..19) jasnější o [dv]. */
    private fun frame(shift: Int, dv: Int) = IntArray(w * gh) { i ->
        val v = (ref[i] + shift + noise[i]).coerceIn(0, 255)
        if (i % w in 24..43 && i / w in 8..19) (v + dv).coerceIn(0, 255) else v
    }

    private val zones = listOf(
        Zone(false, listOf(Zone.Pt(.1f, .1f), Zone.Pt(.6f, .15f), Zone.Pt(.5f, .7f))),
        Zone(true, listOf(Zone.Pt(.25f, .25f), Zone.Pt(.5f, .25f), Zone.Pt(.5f, .6f), Zone.Pt(.2f, .55f))))

    /** Čísla spočítal detektor z Pi (`changed_cells` v camera/zones.py) nad stejnými daty; -1 = pod prahem. */
    @Test fun findsTheSameMotionAsThePi() {
        assertEquals(60, gh)
        assertEquals(373, MotionMap.mask(zones, gh).count { it })
        // posun jasu, zjasnění místa, citlivost, s oblastmi (0/1), počet změněných buněk
        val expected = listOf(
            listOf(0, 10, 25, 0, -1), listOf(0, 10, 25, 1, -1), listOf(0, 10, 78, 0, 44), listOf(0, 10, 78, 1, 31),
            listOf(0, 10, 85, 0, 146), listOf(0, 10, 85, 1, 95), listOf(0, 10, 100, 0, 240), listOf(0, 10, 100, 1, 157),
            listOf(0, 14, 25, 0, -1), listOf(0, 14, 25, 1, -1), listOf(0, 14, 78, 0, 240), listOf(0, 14, 78, 1, 157),
            listOf(0, 14, 85, 0, 240), listOf(0, 14, 85, 1, 157), listOf(0, 14, 100, 0, 240), listOf(0, 14, 100, 1, 157),
            listOf(0, 40, 25, 0, 240), listOf(0, 40, 25, 1, 157), listOf(0, 40, 78, 0, 240), listOf(0, 40, 78, 1, 157),
            listOf(0, 40, 85, 0, 240), listOf(0, 40, 85, 1, 157), listOf(0, 40, 100, 0, 240), listOf(0, 40, 100, 1, 157),
            listOf(-12, 10, 25, 0, -1), listOf(-12, 10, 25, 1, -1), listOf(-12, 10, 78, 0, 44), listOf(-12, 10, 78, 1, 31),
            listOf(-12, 10, 85, 0, 146), listOf(-12, 10, 85, 1, 95), listOf(-12, 10, 100, 0, 240), listOf(-12, 10, 100, 1, 157),
            listOf(-12, 14, 25, 0, -1), listOf(-12, 14, 25, 1, -1), listOf(-12, 14, 78, 0, 240), listOf(-12, 14, 78, 1, 157),
            listOf(-12, 14, 85, 0, 240), listOf(-12, 14, 85, 1, 157), listOf(-12, 14, 100, 0, 240), listOf(-12, 14, 100, 1, 157),
            listOf(-12, 40, 25, 0, 240), listOf(-12, 40, 25, 1, 157), listOf(-12, 40, 78, 0, 240), listOf(-12, 40, 78, 1, 157),
            listOf(-12, 40, 85, 0, 240), listOf(-12, 40, 85, 1, 157), listOf(-12, 40, 100, 0, 240), listOf(-12, 40, 100, 1, 157),
            listOf(25, 10, 25, 0, -1), listOf(25, 10, 25, 1, -1), listOf(25, 10, 78, 0, 44), listOf(25, 10, 78, 1, 31),
            listOf(25, 10, 85, 0, 146), listOf(25, 10, 85, 1, 95), listOf(25, 10, 100, 0, 240), listOf(25, 10, 100, 1, 157),
            listOf(25, 14, 25, 0, -1), listOf(25, 14, 25, 1, -1), listOf(25, 14, 78, 0, 240), listOf(25, 14, 78, 1, 157),
            listOf(25, 14, 85, 0, 240), listOf(25, 14, 85, 1, 157), listOf(25, 14, 100, 0, 240), listOf(25, 14, 100, 1, 157),
            listOf(25, 40, 25, 0, 240), listOf(25, 40, 25, 1, 157), listOf(25, 40, 78, 0, 240), listOf(25, 40, 78, 1, 157),
            listOf(25, 40, 85, 0, 240), listOf(25, 40, 85, 1, 157), listOf(25, 40, 100, 0, 240), listOf(25, 40, 100, 1, 157))
        for ((shift, dv, sens, z, n) in expected) {
            val cells = MotionMap.changed(frame(shift, dv), ref, MotionMap.mask(if (z == 1) zones else emptyList(), gh), sens.toDouble())
            assertEquals("$shift $dv $sens $z", n, cells?.cardinality() ?: -1)
        }
    }

    @Test fun framesTheMovingPlaceAndSkipsLoneDots() {
        val cells = MotionMap.changed(frame(-12, 40), ref, MotionMap.mask(emptyList(), gh), 85.0)!!
        cells.set(59 * w + 79)                         // šum v rohu
        assertEquals(listOf(MotionMap.Box(24f / w, 8f / gh, 44f / w, 20f / gh)), MotionMap.boxes(cells, gh))
        assertTrue(MotionMap.boxes(BitSet(), gh).isEmpty())
        // úzký pruh kolem velkého klidného místa: rámeček by tvrdil, že se hýbe i to uvnitř
        val ring = BitSet().apply { for (x in 10..60) for (y in 10..50) if (x == 10 || x == 60 || y == 10 || y == 50) set(y * w + x) }
        assertTrue(MotionMap.boxes(ring, gh).isEmpty())
    }

    /** Obraz číslo [k]: klidná scéna se šumem, posunutá o [shift], s jasnějším místem od sloupce [block]. */
    private fun picture(k: Int, shift: Int = 0, block: Int? = null) = IntArray(w * gh) { i ->
        val v = (ref[i] + shift + noise[(i + k * 97) % (w * gh)]).coerceIn(0, 255)
        if (block != null && i % w in block until block + 20 && i / w in 8..19) (v + 40).coerceIn(0, 255) else v
    }

    /** (kdy se pohyb potvrdil, ve kterých snímcích se ukáže) */
    private fun scan(n: Int, stepMs: Long, sens: Double, frame: (Int) -> IntArray): Pair<List<Int>, Set<Int>> {
        val s = MotionScan(MotionMap.mask(emptyList(), gh), gh, sens)
        val shown = mutableSetOf<Int>()
        val confirmed = (0 until n).filter { k -> s.next(k, k * stepMs, frame(k)).also { shown += it.keys }.isNotEmpty() }
        return confirmed to shown
    }

    private fun walk(k: Int) = picture(k, block = 10 + 2 * (k - 20).coerceIn(0, 16))

    /** Stejné scény a výsledky jako `tests/test_motion.py` na serveru (`python tests/test_motion.py reference`). */
    @Test fun lightIsNotMotionButMovementIs() {
        val light = mapOf<String, (Int) -> IntArray>(
            "klid" to { k -> picture(k) },
            "rozsvícení" to { k -> picture(k, block = if (k >= 20) 24 else null) },
            "bliknutí" to { k -> picture(k, block = if (k in 20..21) 24 else null) },
            "expozice" to { k -> picture(k, shift = if (k >= 20) -12 else 0) },
            "světlo a expozice" to { k -> picture(k, shift = if (k >= 21) 25 else 0, block = if (k >= 20) 24 else null) },
            "krátký pohyb" to { k -> picture(k, block = 10 + 8 * (k - 20).coerceIn(0, 2)) })
        for ((name, f) in light) for (sens in listOf(25.0, 75.0, 100.0)) assertEquals("$name $sens", emptyList<Int>(), scan(60, 250, sens, f).first)
        val (confirmed, shown) = scan(60, 250, 75.0, ::walk)
        assertEquals((25..37).toList(), confirmed)
        assertEquals("zvýrazní se i začátek pohybu", (21..37).toSet(), shown)
        assertEquals((25..37).toList(), scan(60, 250, 100.0, ::walk).first)
        assertEquals(emptyList<Int>(), scan(60, 250, 25.0, ::walk).first)
    }

    /** Záznam má víc snímků za sekundu, než kolikrát se Pi podívá; výsledek na tom nesmí záviset. */
    @Test fun frameRateDoesNotMatter() {
        for (step in listOf(33L, 66L, 125L)) {
            val per = (250 / step).toInt()
            assertEquals("$step ms", emptyList<Int>(), scan(60 * per, step, 85.0) { picture(it, block = if (it >= 20 * per) 24 else null) }.first)
            val (_, shown) = scan(60 * per, step, 85.0) { picture(it, block = 10 + 2 * (it / per - 20).coerceIn(0, 16)) }
            assertTrue("$step ms", shown.min() / per in 20..22 && shown.max() / per in 36..38)
            assertTrue("zvýraznění bez děr", shown.size > (shown.max() - shown.min()) * 0.9)
        }
    }

    @Test fun averagesPictureIntoGrid() {
        val grey = { v: Int -> (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        // 160 × 90: levá půlka 100, pravá střídá sloupce 0 a 200
        val px = IntArray(160 * 90) { i -> grey(if (i % 160 < 80) 100 else if (i % 2 == 0) 0 else 200) }
        val h = MotionMap.gridHeight(160, 90)
        assertEquals(45, h)
        assertTrue(MotionMap.luma(px, 160, 90, h).all { it == 100 })
        assertTrue(MotionMap.luma(IntArray(40 * 30) { -1 }, 40, 30, 60).all { it == 255 })   // obraz menší než mřížka
        assertEquals(76, MotionMap.luma(IntArray(80 * 60) { 0xFFFF0000.toInt() }, 80, 60, 60)[0])
    }
}
