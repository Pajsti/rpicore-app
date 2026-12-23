package cz.rpicore.app.core.media

import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import okio.source
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Záznam kamery na disku připravený k přehrání. V paměti je jen zvuk a to, kde v souboru který snímek leží;
 * obrázky se čtou, až když jsou potřeba. Čte dál, i když úklid soubor mezitím smaže.
 */
class ClipFile(val file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val at: LongArray
    private val len: IntArray

    /** Kdy se který snímek ukáže (ms od začátku). */
    val times: LongArray
    val durationMs: Long
    /** Zvuk jako MP3; prázdný, když v záznamu není. */
    val audio: ByteArray
    /** Zvuk tu je, ale v jiném formátu než MP3. */
    val otherAudio: Boolean
    val size get() = times.size

    init {
        val t = ArrayList<Long>(); val a = ArrayList<Long>(); val n = ArrayList<Int>()
        var read = 0L
        val counted = object : ForwardingSource(file.source()) {
            override fun read(sink: Buffer, byteCount: Long) = super.read(sink, byteCount).also { if (it > 0) read += it }
        }
        try {
            counted.buffer().use { src ->
                val r = MkvMjpegReader(src, keepAudio = true)
                // poškozený konec souboru = co se přečetlo, to se přehraje
                while (runCatching { r.next { time, size ->
                        val start = read - src.buffer.size
                        src.skip(size)
                        t += time; a += start; n += size.toInt()
                    } }.getOrNull() != null) Unit
                durationMs = (r.durationMs ?: 0).let { if (it > 0) it else r.lastMs }
                audio = r.audio.readByteArray()
                otherAudio = r.otherAudio
            }
        } catch (e: Throwable) { raf.close(); throw e }
        // Staré klipy mají obraz „zrychlený“ (fps při ukládání ≠ skutečné), délka podle zvuku je správně.
        val span = t.lastOrNull() ?: 0
        val avg = if (t.size > 1) span / (t.size - 1) else 0
        val scale = if (span > 0 && span + avg < durationMs * 0.9) durationMs.toDouble() / (span + avg) else 1.0
        times = LongArray(t.size) { (t[it] * scale).toLong() }
        at = a.toLongArray(); len = n.toIntArray()
    }

    /** Snímek jako JPEG, nebo null, když už ho přečíst nejde (zavřeno, poškozený soubor). */
    fun jpeg(i: Int): ByteArray? = try {
        synchronized(raf) { raf.seek(at[i]); ByteArray(len[i]).also(raf::readFully) }
    } catch (e: IOException) { null }

    override fun close() = synchronized(raf) { raf.close() }
}
