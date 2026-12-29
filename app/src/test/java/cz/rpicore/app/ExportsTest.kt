package cz.rpicore.app

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.model.PiTime
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.time.ZoneId

class ExportsTest {
    @After fun reset() { I18n.lang = "cs" }

    @Test fun fileIsNamedByTheTimeOnThePi() {
        val before = PiTime.zone
        try {
            PiTime.zone = ZoneId.of("Europe/Prague")
            fun item(kind: CamItem.Kind) = CamItem("x", "/x", kind, 1798550950_000, 1798550990_000, 1, "1 B", 1798550965_000)
            assertEquals("Kamera 2026-12-29 14-29-25.mp4", Exports.fileName(item(CamItem.Kind.CLIP)))
            assertEquals("Kamera 2026-12-29 14-29-25 (malá).mp4", Exports.fileName(item(CamItem.Kind.CLIP), Quality.SMALL))
            I18n.lang = "en"
            assertEquals("Camera 2026-12-29 14-29-25 (medium).mp4", Exports.fileName(item(CamItem.Kind.CLIP), Quality.MEDIUM))
            assertEquals("Camera 2026-12-29 14-29-25.jpg", Exports.fileName(item(CamItem.Kind.SNAPSHOT)))
        } finally { PiTime.zone = before }
    }

    /** Barvy → YUV s omezeným rozsahem: hodnoty podle norem BT.601 a BT.709. */
    @Test fun coloursAreConvertedByTheStandard() {
        fun yuv(rgb: Int, w: Int, h: Int): List<Int> {
            val c = Yuv(w, h); c.set(IntArray((w + 3) * h) { rgb or (0xFF shl 24) }, w + 3)      // řádek je delší než obraz
            assertEquals(1, c.y.distinct().size); assertEquals(1, c.u.distinct().size); assertEquals(1, c.v.distinct().size)
            return listOf(c.y[0], c.u[0], c.v[0]).map { it.toInt() and 255 }
        }
        assertEquals(listOf(16, 128, 128), yuv(0x000000, 8, 4)); assertEquals(listOf(235, 128, 128), yuv(0xFFFFFF, 8, 4))
        assertEquals(listOf(81, 90, 240), yuv(0xFF0000, 8, 4)); assertEquals(listOf(145, 54, 34), yuv(0x00FF00, 8, 4)); assertEquals(listOf(41, 240, 110), yuv(0x0000FF, 8, 4))
        assertEquals(listOf(63, 102, 240), yuv(0xFF0000, 8, 720)); assertEquals(listOf(173, 42, 26), yuv(0x00FF00, 8, 720)); assertEquals(listOf(32, 240, 118), yuv(0x0000FF, 8, 720))
    }

    @Test fun everyPixelKeepsItsPlace() {
        val c = Yuv(4, 2)
        c.set(intArrayOf(0, 0xFFFFFF, 0, 0, 0, 0, 0, 0xFFFFFF), 4)
        assertEquals(listOf(16, 235, 16, 16, 16, 16, 16, 235), c.y.map { it.toInt() and 255 })
        assertEquals(2, c.u.size)
        // barva se průměruje ze čtyř bodů: půl červené a půl černé = poloviční odchylka
        c.set(intArrayOf(0xFF0000, 0, 0, 0, 0, 0xFF0000, 0, 0), 4)
        assertEquals(listOf(184, 128), c.v.map { it.toInt() and 255 })
    }

    /** Galerie řadí videa podle času v hlavičce MP4. */
    @Test fun videoGetsTheTimeOfTheRecording() {
        fun box(name: String, vararg inside: Int) = ByteBuffer.allocate(8 + 4 * inside.size).apply {
            putInt(capacity()); put(name.toByteArray()); inside.forEach(::putInt)
        }.array()
        val mvhd = box("mvhd", 0, 111, 222, 1000)
        val moov = ByteBuffer.allocate(8 + mvhd.size).putInt(8 + mvhd.size).put("moov".toByteArray()).put(mvhd).array()
        val head = box("ftyp", 7, 7) + box("mdat", 1, 2, 3)
        val f = File.createTempFile("cas", ".mp4")
        try {
            f.writeBytes(head + moov + box("free", 5))
            setMp4Time(f, 1798550950_123)
            val time = (1798550950L + 2_082_844_800L).toInt()       // sekundy od 1. 1. 1904
            assertArrayEquals(head + moov.copyOf(20) + ByteBuffer.allocate(8).putInt(time).putInt(time).array() + moov.copyOfRange(28, moov.size) + box("free", 5), f.readBytes())
        } finally { f.delete() }
    }

    @Test fun qualityDecidesTheSize() {
        val q = Quality.ORIGINAL
        assertEquals(2_457_600, q.bitRate(640, 480)); assertEquals(480_000, q.bitRate(160, 120)); assertEquals(16_000_000, q.bitRate(1920, 1080))
        assertEquals(1_228_800, Quality.MEDIUM.bitRate(640, 480)); assertEquals(345_600, Quality.SMALL.bitRate(480, 360))
        for (o in listOf(q, Quality.MEDIUM)) assertEquals(1920 to 1080, o.size(1920, 1080))
        assertEquals(480 to 360, Quality.SMALL.size(640, 480)); assertEquals(640 to 360, Quality.SMALL.size(1920, 1080))
        assertEquals(320 to 240, Quality.SMALL.size(320, 240)); assertEquals(638 to 360, Quality.SMALL.size(854, 480 + 1))
    }
}
