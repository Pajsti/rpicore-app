package cz.rpicore.app.core.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/**
 * Downloads clips one at a time: the one that is being watched first, then those that will probably be watched next.
 * A download nobody needs any more ends at once, it would only slow the watched one down; one that is running for a
 * clip that has just been opened goes on.
 *
 * [there] = the file, if it's downloaded already. [fetch] downloads one, [K] says which; it can ask if it is the watched one.
 */
class ClipQueue<K : Any>(private val scope: CoroutineScope, private val there: (K) -> File?, private val fetch: suspend (K, GrowingFile, watched: () -> Boolean) -> Unit) {
    private class Active<K>(val key: K) { val file = GrowingFile(); var job: Job? = null }
    private var active: Active<K>? = null
    private var watched: K? = null
    private var opened: GrowingFile? = null
    private var next: List<K> = emptyList()
    private val failed = HashSet<K>()

    /** The clip for watching: it can be read right away, the rest comes. */
    @Synchronized fun open(key: K): GrowingFile {
        watched = key; failed.clear()
        val f = there(key)?.let { GrowingFile(it) } ?: (active?.takeIf { it.key == key } ?: run { stop(); start(key) }).file
        opened = f
        return f
    }

    /** What to get ready once the watched one is whole, in this order. */
    @Synchronized fun then(keys: List<K>) { next = keys; follow() }

    /** Nobody watches [file] any more. */
    @Synchronized fun close(file: GrowingFile) {
        if (opened !== file) return
        watched = null; opened = null; next = emptyList()
        stop()
    }

    private fun follow() {
        active?.let { if (it.key == watched || it.key in next) return }
        stop()
        if (watched == null || watched in failed) return
        start(next.firstOrNull { it !in failed && there(it) == null } ?: return)
    }

    private fun start(key: K): Active<K> {
        val a = Active(key)
        active = a
        a.job = scope.launch {
            var error: Throwable? = null
            try { fetch(key, a.file) { isWatched(key) } } catch (e: Throwable) { error = e; a.file.fail(e); if (e is CancellationException) throw e } finally { done(a, error) }
        }
        return a
    }

    @Synchronized private fun isWatched(key: K) = watched == key

    @Synchronized private fun done(a: Active<K>, error: Throwable?) {
        if (active !== a) return
        active = null
        if (error != null) failed += a.key
        follow()
    }

    private fun stop() { active?.let { active = null; it.job?.cancel() } }
}
