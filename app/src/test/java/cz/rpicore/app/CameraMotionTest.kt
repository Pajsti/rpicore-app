package cz.rpicore.app

import cz.rpicore.app.ui.screens.Frames
import cz.rpicore.app.ui.screens.MotionAt
import cz.rpicore.app.ui.screens.MotionMap
import cz.rpicore.app.ui.screens.MotionScan
import cz.rpicore.app.ui.screens.MotionSetup
import cz.rpicore.app.ui.screens.Zone
import cz.rpicore.app.ui.screens.findMotion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.BitSet
import java.util.Collections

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

    /** Mřížka obrazu, do kterého server vložil datum a čas; poslední čtyři řádky spočítané z opravdového proužku. */
    private fun stamped(bottom: String) = bottom.chunked(2).map { it.toInt(16) }.let { b -> IntArray(w * gh) { if (it < 56 * w) ref[it] else b[it - 56 * w] } }

    @Test fun runningClockInThePictureIsNotMotion() {
        val at07 = stamped(
            "ab94675d71756c69675a484b57626b696c91b7b6a18062544f52555755473d38497ba0afa888695169adae765d5c5e636868513d7ac5944774b588443e506783a6ac6a4a94ccbca598897e839da28e83" +
            "1046484c10214246291046414f463d421021424c31104d354b10284f4c311010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010" +
            "104f52831a10624f251a4f6b774f687e101062541e3e5842723e5677541e1010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010" +
            "104c35352a214c4c252a4c2e394c2e3d10214c29102a442f3d2a183929101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010")
        val at18 = stamped(
            "ab94675d71756c69675a484b57626b696c91b7b6a18062544f52555755473d38497ba0afa888695169adae765d5c5e636868513d7ac5944774b588443e506783a6ac6a4a94ccbca598897e839da28e83" +
            "1046484c10214246291046414f463d421021424c31104d354b1021424d2c1010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010" +
            "104f52831a10624f251a4f6b774f687e101062541e3e5842723e106279491010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010" +
            "104c35352a214c4c252a4c2e394c2e3d10214c29102a442f3d2a214c3e1c1010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010101010")
        assertNotNull("bez vynechání by se jako pohyb ukázaly sekundy", MotionMap.changed(at18, at07, MotionMap.mask(emptyList(), gh), 100.0))
        val strip = MotionMap.stamp(at07, gh, 640, 480)
        assertEquals(MotionMap.Stamp(0 until w, 56 until 60), strip)
        val mask = MotionMap.mask(emptyList(), gh, strip)
        assertNull(MotionMap.changed(at18, at07, mask, 100.0))
        // obraz bez data, ani úplná tma se neořezávají
        for (grid in listOf(ref, IntArray(w * gh) { 12 }, IntArray(w * gh) { if (it / w >= 57) 12 else ref[it] }))
            for ((x, y) in listOf(640 to 480, 1280 to 960, 320 to 240)) assertNull(MotionMap.stamp(grid, gh, x, y))
        // pohyb nad proužkem se ukáže dál
        val moved = at18.copyOf().also { g -> for (y in 20..26) for (x in 30..40) g[y * w + x] = (g[y * w + x] + 90).coerceAtMost(255) }
        assertEquals(1, MotionMap.boxes(MotionMap.changed(moved, at07, mask, 75.0)!!, gh).size)
    }

    /** Mřížka obrazu se štítkem, který tam server vkládá teď: 30 × 3 buňky od třetího sloupce, čísla spočítaná z opravdového. */
    private fun labelled(grid: IntArray, second: Int, top: Int, height: Int) = IntArray(w * height) {
        val x = it % w - 2; val y = it / w - top
        if (x !in 0..29 || y !in 0..2) grid[it % grid.size] else if (second == 8) LABEL8[y][x] else LABEL7[y][x]
    }

    @Test fun runningClockInTheLabelIsNotMotion() {
        val all = MotionMap.mask(emptyList(), gh)
        val a = labelled(ref, 7, 55, gh); val b = labelled(ref, 8, 55, gh)
        assertNotNull(MotionMap.changed(b, a, all, 100.0))
        val stamp = MotionMap.stamp(a, gh, 640, 480)!!
        assertEquals(MotionMap.Stamp(2..31, 54..57), stamp)              // o řádek víc, bloky můžou mít na výšku 16 bodů
        val mask = MotionMap.mask(emptyList(), gh, stamp)
        assertEquals(w * gh - 120, mask.count { it })
        assertNull(MotionMap.changed(b, a, mask, 100.0))
        // vedle štítku se pohyb ukáže dál
        val moved = b.copyOf().also { g -> for (y in 54..58) for (x in 34..40) g[y * w + x] = (g[y * w + x] + 90).coerceAtMost(255) }
        assertEquals(1, MotionMap.boxes(MotionMap.changed(moved, a, mask, 75.0)!!, gh).size)
        // 1280 × 720 má písmo dvakrát větší, v mřížce je tedy stejně velký
        assertEquals(MotionMap.Stamp(2..31, 40..42), MotionMap.stamp(labelled(ref, 7, 40, 45), 45, 1280, 720))
        assertNull(MotionMap.stamp(a, gh, 200, 150))
    }

    private val LABEL7 = arrayOf(
        intArrayOf(45, 88, 65, 60, 16, 55, 47, 88, 19, 20, 88, 62, 64, 88, 59, 45, 16, 55, 47, 99, 21, 16, 95, 49, 61, 16, 60, 64, 99, 45),
        intArrayOf(17, 98, 82, 112, 26, 44, 72, 98, 22, 22, 98, 101, 105, 98, 111, 99, 16, 44, 70, 98, 39, 40, 126, 43, 97, 62, 100, 104, 98, 16),
        intArrayOf(49, 84, 53, 35, 42, 50, 67, 84, 33, 37, 84, 45, 49, 84, 45, 45, 16, 50, 59, 40, 29, 32, 73, 56, 44, 42, 40, 40, 40, 40))
    private val LABEL8 = arrayOf(
        intArrayOf(45, 88, 65, 60, 16, 55, 47, 88, 19, 20, 88, 62, 64, 88, 59, 45, 16, 55, 47, 99, 21, 16, 95, 49, 61, 16, 60, 62, 99, 43),
        intArrayOf(17, 98, 82, 112, 26, 44, 72, 98, 22, 22, 98, 101, 105, 98, 111, 99, 16, 44, 70, 98, 39, 40, 126, 43, 97, 62, 100, 111, 163, 24),
        intArrayOf(49, 84, 53, 35, 42, 50, 67, 84, 33, 37, 84, 45, 49, 84, 45, 45, 16, 50, 59, 40, 29, 32, 73, 56, 44, 42, 40, 42, 72, 42))

    /** Obraz číslo [k]: klidná scéna se šumem, posunutá o [shift], s jasnějším místem od sloupce [block]. */
    private fun picture(k: Int, shift: Int = 0, block: Int? = null) = IntArray(w * gh) { i ->
        val v = (ref[i] + shift + noise[(i + k * 97) % (w * gh)]).coerceIn(0, 255)
        if (block != null && i % w in block until block + 20 && i / w in 8..19) (v + 40).coerceIn(0, 255) else v
    }

    private fun walk(k: Int) = picture(k, block = 10 + 2 * (k - 20).coerceIn(0, 16))

    private fun found(sens: Double, frame: (Int) -> IntArray): List<Int> {
        val s = MotionScan(MotionMap.mask(emptyList(), gh), gh, sens)
        return (0 until 60).filter { k -> s.next(k * 250L, frame(k)) != null }
    }

    /** Stejné scény a výsledky jako `tests/test_motion.py` na serveru (`python tests/test_motion.py reference`). */
    @Test fun findsLightAndMovementLikeThePi() {
        assertEquals(emptyList<Int>(), found(100.0) { picture(it) })
        assertEquals("rozsvícení", listOf(20, 21), found(75.0) { picture(it, block = if (it >= 20) 24 else null) })
        assertEquals("bliknutí", (20..23).toList(), found(75.0) { picture(it, block = if (it in 20..21) 24 else null) })
        assertEquals((21..37).toList(), found(75.0, ::walk))
        assertEquals(emptyList<Int>(), found(25.0, ::walk))
    }

    /** Jediný odlišný snímek (skok expozice) se nesmí ztratit při žádném fps, porovnává se s obrazem o půl sekundy starším. */
    @Test fun findsMotionLastingOneFrame() {
        for ((step, back) in listOf(133L to 4, 33L to 14, 266L to 2, 1000L to 1)) {
            val scan = MotionScan(MotionMap.mask(emptyList(), gh), gh, 85.0)
            val hits = (0 until 60).filter { i -> scan.next(i * step, if (i == 20) frame(0, 40) else ref) != null }
            assertEquals("$step ms", listOf(20, 20 + back), hits)
        }
    }

    /** Záznam o [n] snímcích po [step] ms, z kterých je zatím stažených [loaded]. */
    private inner class Clip(val n: Int, val step: Long = 250, var loaded: Int = n, val frame: (Int) -> IntArray?) : Frames {
        val read: MutableList<Int> = Collections.synchronizedList(mutableListOf<Int>())
        override val size get() = loaded
        override val complete get() = loaded == n
        override val durationMs get() = n * step
        override fun time(i: Int): Long { check(i < loaded) { "snímek $i ještě není" }; return i * step }
        override fun grid(i: Int): Frames.Grid? { read += i; return frame(i)?.let { Frames.Grid(it, gh) { null } } }
    }

    private fun search(c: Clip, sens: Double = 75.0, watching: () -> Int = { 0 }): List<Int> {
        val out = sortedMapOf<Int, MotionAt>()
        var searched = 0
        runBlocking { findMotion(c, MotionSetup(emptyList(), sens), watching) { new, n -> out += new; assertTrue(n >= searched); searched = n } }
        assertEquals("prohledané všechno", c.n, searched)
        return out.keys.toList()
    }

    @Test fun searchingARecordingFindsTheSameWhateverTheOrder() {
        val all = found(75.0, ::walk)
        assertEquals(all, search(Clip(60, frame = ::walk)))
        // začne tam, kde se člověk dívá, a zbytek doplní; přehrávání mezitím běží, přeskočí dozadu a na konec
        val c = Clip(60, frame = ::walk)
        val places = ArrayDeque(listOf(40, 41, 42, 25, 26, 59, 59, 3))
        assertEquals(all, search(c) { places.removeFirstOrNull() ?: 0 })
        assertEquals((38..45).toSet(), c.read.take(8).toSet())     // čtou se najednou, na pořadí nezáleží
    }

    @Test fun searchesWhatIsDownloadedAndWaitsForTheRest() {
        val c = Clip(60, loaded = 5, frame = ::walk)
        var polls = 0
        val hits = search(c) { if (++polls % 3 == 0) c.loaded = (c.loaded + 9).coerceAtMost(c.n); c.loaded - 1 }
        assertEquals(found(75.0, ::walk), hits)
    }

    @Test fun damagedFramesAreSkippedAndLongRecordingsCheckedSparsely() {
        assertEquals(found(75.0, ::walk) - listOf(25, 30), search(Clip(60) { if (it == 25 || it == 30) null else walk(it) }))
        val still = picture(0)
        val hour = Clip(36_000, step = 100) { still }
        assertTrue(search(hour).isEmpty())
        assertTrue("${hour.read.size}", hour.read.size in 3_000..4_000)
        assertEquals(hour.read.size, hour.read.distinct().size)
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
