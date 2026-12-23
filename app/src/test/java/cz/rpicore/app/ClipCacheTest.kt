package cz.rpicore.app

import cz.rpicore.app.core.media.ClipCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class ClipCacheTest {
    private fun dir() = Files.createTempDirectory("clips").toFile()

    @Test fun secondLoadComesFromDisk() = runBlocking {
        val c = ClipCache(dir(), maxBytes = 1_000_000)
        val n = AtomicInteger()
        val a = c.load("/r/a.mkv", 3) { n.incrementAndGet(); it.writeBytes(byteArrayOf(1, 2, 3)) }
        val b = c.load("/r/a.mkv", 3) { n.incrementAndGet(); it.writeBytes(byteArrayOf(9)) }
        assertEquals(a, b); assertArrayEquals(byteArrayOf(1, 2, 3), b.readBytes())
        assertEquals(1, n.get()); assertTrue(c.has("/r/a.mkv", 3))
    }

    @Test fun concurrentLoadsFetchOnce() = runBlocking {
        val c = ClipCache(dir(), maxBytes = 1_000_000)
        val n = AtomicInteger()
        val fetch: suspend (File) -> Unit = { n.incrementAndGet(); delay(100); it.writeBytes(ByteArray(10)) }
        val x = async { c.load("/r/b.mkv", 10, fetch) }
        val y = async { c.load("/r/b.mkv", 10, fetch) }
        x.await(); y.await()
        assertEquals(1, n.get())
    }

    @Test fun failedOrCancelledDownloadLeavesNothing() = runBlocking {
        val d = dir()
        val c = ClipCache(d, maxBytes = 1_000_000)
        assertTrue(runCatching { c.load("/r/a.mkv", 3) { it.writeBytes(ByteArray(2)); throw IOException("výpadek") } }.isFailure)
        val job = launch(Dispatchers.Default) { c.load("/r/b.mkv", 3) { it.writeBytes(ByteArray(2)); awaitCancellation() } }
        while (d.list().isNullOrEmpty()) delay(5)
        c.clear()                                      // rozdělané stahování úklid nechá být
        assertEquals(1, d.list()!!.size)
        job.cancelAndJoin()
        assertTrue(c.isEmpty())
        c.load("/r/b.mkv", 3) { it.writeBytes(ByteArray(3)) }
        assertTrue(c.has("/r/b.mkv", 3))
    }

    @Test fun pruneDropsUnusedClipsAndClearAll() = runBlocking {
        val d = dir()
        val c = ClipCache(d, maxBytes = 1_000_000, ttlMs = 900_000)
        c.load("/r/old.mkv", 1) { it.writeBytes(byteArrayOf(1)) }.setLastModified(System.currentTimeMillis() - 1_000_000)
        c.load("/r/new.mkv", 1) { it.writeBytes(byteArrayOf(2)) }
        c.prune()
        assertFalse(c.has("/r/old.mkv", 1)); assertTrue(c.has("/r/new.mkv", 1))
        c.clear()
        assertTrue(c.isEmpty())
    }

    @Test fun sizeCapEvictsOldestFirst() = runBlocking {
        val c = ClipCache(dir(), maxBytes = 25)
        c.load("/r/1.mkv", 10) { it.writeBytes(ByteArray(10)) }.setLastModified(System.currentTimeMillis() - 60_000)
        c.load("/r/2.mkv", 10) { it.writeBytes(ByteArray(10)) }
        c.load("/r/3.mkv", 10) { it.writeBytes(ByteArray(10)) }
        assertFalse(c.has("/r/1.mkv", 10)); assertTrue(c.has("/r/2.mkv", 10)); assertTrue(c.has("/r/3.mkv", 10))
    }
}
