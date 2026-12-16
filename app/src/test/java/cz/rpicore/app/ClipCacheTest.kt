package cz.rpicore.app

import cz.rpicore.app.core.media.ClipCache
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class ClipCacheTest {
    private fun dir() = Files.createTempDirectory("clips").toFile()

    @Test fun secondLoadComesFromDisk() = runBlocking {
        val c = ClipCache(dir(), maxBytes = 1_000_000)
        val n = AtomicInteger()
        val a = c.load("/r/a.mkv", 3) { n.incrementAndGet(); byteArrayOf(1, 2, 3) }
        val b = c.load("/r/a.mkv", 3) { n.incrementAndGet(); byteArrayOf(9) }
        assertArrayEquals(a, b); assertEquals(1, n.get()); assertTrue(c.has("/r/a.mkv", 3))
    }

    @Test fun concurrentLoadsFetchOnce() = runBlocking {
        val c = ClipCache(dir(), maxBytes = 1_000_000)
        val n = AtomicInteger()
        val fetch: suspend () -> ByteArray = { n.incrementAndGet(); delay(100); ByteArray(10) }
        val x = async { c.load("/r/b.mkv", 10, fetch) }
        val y = async { c.load("/r/b.mkv", 10, fetch) }
        x.await(); y.await()
        assertEquals(1, n.get())
    }

    @Test fun pruneDropsClipsUnusedForAnHour() = runBlocking {
        val d = dir()
        val c = ClipCache(d, maxBytes = 1_000_000, ttlMs = 3_600_000)
        c.load("/r/old.mkv", 1) { byteArrayOf(1) }
        c.load("/r/new.mkv", 1) { byteArrayOf(2) }
        d.listFiles()!!.first { it.readBytes()[0] == 1.toByte() }.setLastModified(System.currentTimeMillis() - 3_700_000)
        c.prune()
        assertFalse(c.has("/r/old.mkv", 1)); assertTrue(c.has("/r/new.mkv", 1))
    }

    @Test fun sizeCapEvictsOldestFirst() = runBlocking {
        val d = dir()
        val c = ClipCache(d, maxBytes = 25)
        c.load("/r/1.mkv", 10) { ByteArray(10) }
        d.listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() - 60_000) }
        c.load("/r/2.mkv", 10) { ByteArray(10) }
        c.load("/r/3.mkv", 10) { ByteArray(10) }
        assertFalse(c.has("/r/1.mkv", 10)); assertTrue(c.has("/r/2.mkv", 10)); assertTrue(c.has("/r/3.mkv", 10))
    }
}
