package cz.rpicore.app.core.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Stažené klipy kamery na disku (cache aplikace): opakované přehrání ani přednačtení nestahuje znovu.
 *
 * Klip se smaže [ttlMs] (1 h) po posledním použití: čas se obnoví při otevření i při odchodu z klipu
 * ([touch]). Úklid ([prune]) běží při startu a při odchodu z klipu; [maxBytes] je pojistka proti
 * zaplnění (nejdřív jdou nejstarší).
 */
class ClipCache(private val dir: File, private val maxBytes: Long, private val ttlMs: Long = 60 * 60_000L) {
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun key(path: String, size: Long): String {
        val h = MessageDigest.getInstance("SHA-1").digest("$path|$size".toByteArray())
        return h.joinToString("") { "%02x".format(it) }.take(24) + ".mkv"
    }

    private fun file(path: String, size: Long) = File(dir, key(path, size))

    /** Je klip už stažený? (Bez čtení.) */
    fun has(path: String, size: Long) = file(path, size).isFile

    /**
     * Klip z disku, nebo ho stáhne přes [fetch] a uloží. Souběžné volání pro stejný klip (přehrání +
     * přednačtení) stahuje jen jednou.
     */
    suspend fun load(path: String, size: Long, fetch: suspend () -> ByteArray): ByteArray {
        val f = file(path, size)
        return locks.getOrPut(f.name) { Mutex() }.withLock {
            withContext(Dispatchers.IO) { if (f.isFile) runCatching { f.readBytes() }.getOrNull()?.also { f.setLastModified(System.currentTimeMillis()) } else null }
                ?: fetch().also { bytes ->
                    withContext(Dispatchers.IO) {
                        runCatching {
                            dir.mkdirs()
                            val tmp = File(dir, f.name + ".part")
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(f)) tmp.delete()
                        }
                        trimToSize()
                    }
                }
        }
    }

    /** Klip opuštěn → hodina běží od teď. */
    fun touch(path: String, size: Long) { file(path, size).takeIf { it.isFile }?.setLastModified(System.currentTimeMillis()) }

    /** Smaže klipy nepoužité déle než [ttlMs] (a nedokončená stažení). */
    fun prune(now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".part") && now - f.lastModified() > 10 * 60_000L) f.delete()
            else if (now - f.lastModified() > ttlMs && locks[f.name]?.isLocked != true) f.delete()
        }
    }

    private fun trimToSize() {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".mkv") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            if (locks[f.name]?.isLocked == true) continue
            total -= f.length(); f.delete()
        }
    }
}
