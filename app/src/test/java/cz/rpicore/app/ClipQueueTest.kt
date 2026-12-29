package cz.rpicore.app

import cz.rpicore.app.core.media.ClipCache
import cz.rpicore.app.core.media.ClipFile
import cz.rpicore.app.core.media.ClipQueue
import cz.rpicore.app.core.media.GrowingBytes
import cz.rpicore.app.core.media.GrowingFile
import cz.rpicore.app.ui.screens.PlayOrder
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** The watched clip comes first and is readable while it's being downloaded; others don't slow it down. */
class ClipQueueTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() = scope.cancel()

    private val cache = ClipCache(Files.createTempDirectory("clips").toFile(), maxBytes = 1_000_000)
    private val log = CopyOnWriteArrayList<String>()
    /** Clips whose download may go on; the others wait after their first half. */
    private val free = CopyOnWriteArrayList<String>()
    private val broken = CopyOnWriteArrayList<String>()

    private val queue = ClipQueue<String>(scope, there = { cache.find(it, 4) }, fetch = { k, to, watched ->
        cache.load(k, 4, to) { f ->
            log += "start $k" + if (watched()) "!" else ""
            try {
                f.attempt(4)
                if (k in broken) throw IOException("výpadek")
                f.write(k.repeat(2).toByteArray(), 2)
                while (k !in free) delay(5)
                f.write(k.repeat(2).toByteArray(), 2)
            } catch (e: CancellationException) { log += "stop $k"; throw e }
        }
    })

    private suspend fun until(what: () -> Boolean) = withTimeout(5_000) { while (!what()) delay(5) }

    @Test fun watchedClipIsReadBeforeItIsWhole() = runBlocking {
        val f = queue.open("a")
        withContext(Dispatchers.IO) { assertTrue(f.await(2) { true }) }
        val open = f.open()                               // stays open over the rename at the end
        assertFalse(f.complete)
        free += "a"
        withContext(Dispatchers.IO) { assertTrue(f.await(4) { true }); assertFalse(f.await(5) { true }) }
        assertTrue(f.complete); assertEquals(4L, open.size()); open.close()
        assertTrue(cache.has("a", 4))
    }

    @Test fun nextOnesWaitForTheWatchedOne() = runBlocking {
        queue.open("a"); queue.then(listOf("b", "c"))
        until { "start a!" in log }; delay(50)
        assertEquals(listOf("start a!"), log.toList())
        free += "a"; until { "start b" in log }
        free += "b"; until { "start c" in log }
        assertEquals(listOf("start a!", "start b", "start c"), log.toList())
    }

    @Test fun openingTheOneOnItsWayGoesOnAndAnotherOneStopsIt() = runBlocking {
        free += "a"; queue.open("a"); queue.then(listOf("b", "c"))
        until { "start b" in log }
        val b = queue.open("b"); queue.then(listOf("c"))
        assertEquals("nestahuje se znovu", 1, log.count { it.startsWith("start b") })
        // something else: the running one ends at once and the chosen one starts
        queue.open("d"); until { "start d!" in log && "stop b" in log }
        until { b.error != null }
        // back to one that is whole: nothing starts for it, what is wanted next goes on
        queue.open("a"); queue.then(listOf("d")); delay(50)
        assertEquals(1, log.count { it.startsWith("start d") }); assertFalse("stop d" in log)
    }

    @Test fun closingEndsEverythingButOnlyForTheOpenOne() = runBlocking {
        val a = queue.open("a"); until { "start a!" in log }
        val again = queue.open("a")
        assertSame(a, again)
        val b = queue.open("b"); until { "start b!" in log }
        queue.close(a); delay(50); assertFalse("stop b" in log)      // the previous player ends later than the new one starts
        queue.close(b); until { "stop b" in log }
        queue.then(listOf("c")); delay(50); assertFalse("start c" in log)
    }

    @Test fun whatCannotBeDownloadedIsSkippedAndCanBeTriedAgain() = runBlocking {
        free += "a"; free += "c"; broken += "b"
        queue.open("a"); queue.then(listOf("b", "c"))
        until { cache.has("c", 4) }
        assertEquals(1, log.count { it == "start b" })
        val b = queue.open("b"); until { b.error != null }
        broken -= "b"; free += "b"
        val again = queue.open("b"); until { again.complete }
        assertNull(again.error)
    }

    @Test fun soundWaitsForMore() = runBlocking {
        val s = GrowingBytes(); val b = ByteArray(10)
        s.append(byteArrayOf(1, 2, 3))
        assertEquals(2, s.read(1, b, 4, 9)); assertEquals(listOf<Byte>(2, 3), b.toList().subList(4, 6))
        val later = async(Dispatchers.IO) { s.read(3, b, 0, 10) }
        delay(50); assertFalse(later.isCompleted)
        s.append(ByteArray(40_000) { 7 }); assertEquals(10, later.await())
        s.finish(); assertEquals(-1, s.read(40_003, b, 0, 1)); assertEquals(40_003, s.toByteArray().size)
    }

    @Test fun playsOnlyWhenItWontStopAgain() {
        // comes four times faster than it plays: right away
        assertTrue(ClipFile.enough(0, 1_000, 30_000, 250, playing = false))
        assertFalse(ClipFile.enough(0, 400, 30_000, 100, playing = false))
        // half the speed: only when the rest comes in time
        assertFalse(ClipFile.enough(0, 5_000, 30_000, 10_000, playing = false))
        assertTrue(ClipFile.enough(0, 17_000, 30_000, 34_000, playing = false))
        // what plays goes on while there is something to play
        assertTrue(ClipFile.enough(4_000, 5_000, 30_000, 10_000, playing = true))
        assertFalse(ClipFile.enough(4_900, 5_000, 30_000, 10_000, playing = true))
        // unknown length
        assertTrue(ClipFile.enough(0, 1_000, 0, 250, playing = false))
    }

    @Test fun twoStepsTheSameWaySetTheDirection() {
        var o = PlayOrder(); assertFalse(o.back)
        o = o.step(back = true); assertFalse(o.back)
        o = o.step(back = true); assertTrue(o.back)
        o = o.step(back = false); assertTrue("jeden krok nestačí", o.back)
        o = o.step(back = true); assertTrue(o.back)
        o = o.step(back = false).step(back = false); assertFalse(o.back)
    }
}
