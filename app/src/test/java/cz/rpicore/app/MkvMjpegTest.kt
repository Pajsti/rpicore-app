package cz.rpicore.app

import cz.rpicore.app.core.media.ClipFile
import cz.rpicore.app.core.media.GrowingFile
import cz.rpicore.app.core.media.MkvMjpegReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import cz.rpicore.app.core.model.CamFiles
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.net.RpiClient
import okio.Buffer
import okio.buffer
import okio.source
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId

class MkvMjpegTest {
    // --- minimální EBML zapisovač pro syntetický soubor
    private fun id(v: Long): ByteArray { val n = when { v > 0xFFFFFF -> 4; v > 0xFFFF -> 3; v > 0xFF -> 2; else -> 1 }; return ByteArray(n) { ((v shr (8 * (n - 1 - it))) and 0xFF).toByte() } }
    private fun size(v: Int) = byteArrayOf(0x10, ((v shr 16) and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte()) // 4B vint
    private fun el(i: Long, body: ByteArray) = id(i) + size(body.size) + body
    private fun uint(i: Long, v: Long) = el(i, byteArrayOf(((v shr 8) and 0xFF).toByte(), (v and 0xFF).toByte()))
    private fun block(track: Int, rel: Int, data: ByteArray) = el(0xA3, byteArrayOf((0x80 or track).toByte(), (rel shr 8).toByte(), rel.toByte(), 0x80.toByte()) + data)
    private fun jpeg(tag: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), tag.toByte(), 0xFF.toByte(), 0xD9.toByte())

    private fun synthetic(): ByteArray {
        val tracks = el(0x1654AE6B,
            el(0xAE, uint(0xD7, 1) + el(0x86, "V_MJPEG".toByteArray())) +
            el(0xAE, uint(0xD7, 2) + el(0x86, "A_MPEG/L3".toByteArray())))
        val info = el(0x1549A966, uint(0x2AD7B1, 1000) /* 1 µs → škála 1000 ns */)
        // Škála 1000 ns: timecode 66_000 = 66 ms
        val c1 = el(0x1F43B675, uint(0xE7, 0) + block(1, 0, jpeg(1)) + block(2, 10, byteArrayOf(1, 2, 3)) + block(1, 66 * 1000 / 1000, jpeg(2)))
        val c2 = el(0x1F43B675, uint(0xE7, 1000) + block(1, 0, jpeg(3)))
        val seg = el(0x18538067, info + tracks + c1 + c2)
        return ByteArrayOutputStream().apply { write(el(0x1A45DFA3, ByteArray(0))); write(seg) }.toByteArray()
    }

    @Test fun readsOnlyVideoFramesWithTimes() {
        val r = MkvMjpegReader(Buffer().write(synthetic()))
        val frames = generateSequence { r.next() }.toList()
        assertEquals(3, frames.size)
        assertEquals(listOf(1, 2, 3), frames.map { it.jpeg[2].toInt() })
        // škála 1000 ns → rel 66 = 0,066 ms → 0; cluster 1000 → 1 ms
        assertEquals(listOf(0L, 0L, 1L), frames.map { it.timeMs })
    }

    @Test fun keepsMp3SoundOnlyWhenAsked() {
        val r = MkvMjpegReader(Buffer().write(synthetic()), keepAudio = true)
        assertEquals(3, generateSequence { r.next() }.count())
        assertEquals(listOf<Byte>(1, 2, 3), r.audio.readByteArray().toList())
        assertEquals(false, r.otherAudio)
        val plain = MkvMjpegReader(Buffer().write(synthetic()))
        generateSequence { plain.next() }.count()
        assertEquals(0L, plain.audio.size)
        // jiný formát zvuku: poznat, že tam je, a nevydávat ho za MP3
        val aac = MkvMjpegReader(Buffer().write(String(synthetic(), Charsets.ISO_8859_1).replace("A_MPEG/L3", "A_AAC/XYZ").toByteArray(Charsets.ISO_8859_1)), keepAudio = true)
        assertEquals(3, generateSequence { aac.next() }.count())
        assertEquals(0L, aac.audio.size)
        assertTrue(aac.otherAudio)
    }

    private fun open(data: ByteArray) = ClipFile(File.createTempFile("clip", ".mkv").apply { deleteOnExit(); writeBytes(data) })

    @Test fun clipFileReadsPicturesFromDisk() {
        // značka konce, kterou server přidává k menší kvalitě, nesmí vadit
        val c = open(synthetic() + RpiClient.CLIP_END)
        assertEquals(listOf(1, 2, 3), (0 until c.size).map { c.jpeg(it)!![2].toInt() })
        assertArrayEquals(jpeg(2), c.jpeg(1))
        assertArrayEquals(longArrayOf(0, 0, 1), c.times)
        assertArrayEquals(byteArrayOf(1, 2, 3), c.audio)
        assertEquals(1L, c.durationMs)                       // délka v souboru chybí → poslední blok
        c.close()
        assertNull(c.jpeg(0))
        // uříznutý soubor: přehraje se, co dorazilo
        val cut = open(synthetic().let { it.copyOf(it.size - 2) })
        assertEquals(2, cut.size); assertArrayEquals(jpeg(2), cut.jpeg(1)); cut.close()
        open(byteArrayOf(1, 2, 3)).use { assertEquals(0, it.size) }
    }

    @Test fun clipIsReadWhileItIsComing() = runBlocking {
        val data = synthetic(); val dir = java.nio.file.Files.createTempDirectory("clip").toFile()
        val f = GrowingFile().apply { start(File(dir, "a.part"), File(dir, "a.mkv")); attempt(data.size.toLong()) }
        val c = ClipFile(f)
        val reading = launch(Dispatchers.IO) { c.load { isActive } }
        fun send(from: Int, to: Int) = f.write(data.copyOfRange(from, to), to - from)
        suspend fun frames(n: Int) = withTimeout(5_000) { while (c.size < n) delay(5) }
        val second = String(data, Charsets.ISO_8859_1).lastIndexOf(String(jpeg(2), Charsets.ISO_8859_1))
        send(0, second + 2)                                  // první snímek, zvuk a kousek druhého snímku
        frames(1); delay(50)
        assertEquals(1, c.size); assertArrayEquals(jpeg(1), c.jpeg(0)); assertFalse(c.complete)
        assertEquals(0, c.indexAt(500))
        // spadlé spojení: druhý pokus začne znova, co už tu je, se nezapíše podruhé
        f.attempt(data.size.toLong())
        send(0, second + 10); frames(2)
        assertEquals(ClipFile.Sound.MP3, withTimeout(5_000) { c.begin() })
        send(second + 10, data.size); f.stop(); File(dir, "a.part").renameTo(File(dir, "a.mkv")); f.finish(File(dir, "a.mkv"))
        reading.join()
        assertTrue(c.complete); assertNull(c.error)
        assertArrayEquals(longArrayOf(0, 0, 1), c.times); assertArrayEquals(jpeg(3), c.jpeg(2)); assertArrayEquals(byteArrayOf(1, 2, 3), c.audio)
        assertArrayEquals(data, File(dir, "a.mkv").readBytes())
        c.close()
        // jiný soubor pod stejným jménem se s rozdělaným nesmíchá
        try { GrowingFile().apply { attempt(5); attempt(6) }; fail() } catch (e: java.io.IOException) { }
        // zavření nečeká na zbytek
        val g = GrowingFile().apply { start(File(dir, "b.part"), File(dir, "b.mkv")); attempt(9) }
        val b = ClipFile(g); val r = launch(Dispatchers.IO) { b.load { isActive } }
        g.write(data, 20); delay(30); b.close(); withTimeout(1_000) { r.join() }; g.stop()
        assertNull(withTimeout(1_000) { b.begin() })
    }

    /** Skutečný klip z kamery (není v repu – soukromé video): RPICORE_TEST_CLIP=/cesta/clip.mkv */
    @Test fun realClipIfProvided() {
        val path = System.getenv("RPICORE_TEST_CLIP")
        assumeTrue(path != null && File(path).exists())
        val r = MkvMjpegReader(File(path!!).source().buffer(), keepAudio = true)
        val frames = generateSequence { r.next() }.toList()
        println("frames=${frames.size} first=${frames.first().timeMs} last=${frames.last().timeMs} duration=${r.durationMs} audio=${r.audio.size} ${r.audio.md5().hex()}")
        assertTrue(frames.size > 10)
        assertTrue(frames.all { it.jpeg[0] == 0xFF.toByte() && it.jpeg[1] == 0xD8.toByte() })
        assertTrue(frames.zipWithNext().all { (a, b) -> b.timeMs >= a.timeMs })
        ClipFile(File(path)).use { c ->
            println("clip: ${c.size} times ${c.times.first()}..${c.times.last()} duration=${c.durationMs} audio=${c.audio.size}")
            assertEquals(frames.size, c.size)
            for (i in frames.indices step 7) assertArrayEquals(frames[i].jpeg, c.jpeg(i))
            assertTrue(c.durationMs > 0)
        }
    }

    @Test fun camFilesTimeline() {
        val z = ZoneId.of("Europe/Prague")
        val start = CamFiles.parseTime("clip_20261129_170520.mkv", z)!!
        val items = CamFiles.parse(listOf(
            mapOf("name" to "clip_20261129_170520.mkv", "path" to "/r/clip_20261129_170520.mkv", "size" to 8_800_000, "size_str" to "8.4 MB", "mtime" to (start + 23_000) / 1000.0),
            mapOf("name" to "snap_20261129_170520.jpg", "path" to "/s/snap.jpg", "mtime" to start / 1000.0),
            mapOf("name" to "clip_20261129_170600.mkv.tmp", "path" to "/r/x"),
            mapOf("name" to "random.txt", "path" to "/r/y"),
        ), z)
        assertEquals(2, items.size)
        val clip = items.first { it.kind == CamItem.Kind.CLIP }
        assertEquals("the picture starts 15 s before the motion", 38_000L, clip.durationMs)
        assertEquals(start, clip.atMs)
        assertEquals(0L, clip.distance(start)); assertEquals(2_000L, clip.distance(start - 17_000))
        val short = CamFiles.parse(listOf(mapOf("name" to "clip_20261129_170520_pre8.mkv", "mtime" to (start + 15_000) / 1000.0)), z).single()
        assertEquals(23_000L, short.durationMs); assertEquals(start, short.atMs)
        assertEquals("2026-11-29", clip.day(z).toString())
        assertNotNull(CamFiles.snapshotFor(clip, items.filter { !it.isVideo }))
        assertNull(CamFiles.parseTime("foo.mkv"))
    }
}
