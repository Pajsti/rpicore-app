package cz.rpicore.app.core.media

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Stažené klipy kamery na disku (cache aplikace): opakované přehrání ani přednačtení nestahuje znovu.
 * Přes paměť nejde nikdy celý klip.
 *
 * Klip nepoužitý déle než [ttlMs] smaže [prune] (při startu a při odchodu z klipu), po odchodu z aplikace
 * všechno smaže [clear]. [maxBytes] je pojistka proti zaplnění (nejdřív jdou nejstarší).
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
     * Klip na disku; když tam není, [fetch] ho stáhne do souboru, který dostane. Souběžné volání pro stejný
     * klip (přehrání + přednačtení) stahuje jen jednou, po chybě nebo zrušení nezůstane nic.
     */
    suspend fun load(path: String, size: Long, fetch: suspend (File) -> Unit): File {
        val f = file(path, size)
        return locks.getOrPut(f.name) { Mutex() }.withLock {
            withContext(Dispatchers.IO) {
                if (f.isFile) f.setLastModified(System.currentTimeMillis())
                else {
                    dir.mkdirs()
                    val tmp = File(dir, f.name + ".part")
                    try {
                        fetch(tmp)
                        if (!tmp.renameTo(f)) throw IOException("Záznam nejde uložit")
                    } finally { tmp.delete() }
                    trimToSize()
                }
                f
            }
        }
    }

    /** Jako [load], ale klip jde číst z [to], už když se teprve stahuje. */
    suspend fun load(path: String, size: Long, to: GrowingFile, fetch: suspend (GrowingFile) -> Unit): File =
        load(path, size) { part ->
            to.start(part, file(path, size))
            try { fetch(to) } finally { to.stop() }
        }.also(to::finish)

    /** Už stažený klip. */
    fun find(path: String, size: Long): File? = file(path, size).takeIf { it.isFile }?.also { it.setLastModified(System.currentTimeMillis()) }

    /** Klip opuštěn → čas do smazání běží od teď. */
    fun touch(path: String, size: Long) { file(path, size).takeIf { it.isFile }?.setLastModified(System.currentTimeMillis()) }

    /** Smaže klipy nepoužité déle než [ttlMs] (a nedokončená stažení). */
    fun prune(now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".part") && now - f.lastModified() > 10 * 60_000L) f.delete()
            else if (now - f.lastModified() > ttlMs && locks[f.name]?.isLocked != true) f.delete()
        }
    }

    /** Smaže všechno kromě toho, co se právě stahuje. */
    fun clear() { dir.listFiles()?.forEach { f -> if (locks[f.name.removeSuffix(".part")]?.isLocked != true) f.delete() } }

    fun isEmpty() = dir.list().isNullOrEmpty()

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
