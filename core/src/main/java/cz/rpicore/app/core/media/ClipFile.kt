package cz.rpicore.app.core.media

import kotlinx.coroutines.delay
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Záznam kamery připravený k přehrání. V paměti je jen zvuk a to, kde v souboru který snímek leží; obrázky se čtou,
 * až když jsou potřeba. Čte dál, i když úklid soubor mezitím smaže.
 *
 * Soubor se může teprve stahovat: [load] ho čte tak, jak přichází, a co už přečetl, jde hned přehrát.
 */
class ClipFile(private val source: GrowingFile) : Closeable {
    /** Celý soubor, hned přečtený. */
    constructor(file: File) : this(GrowingFile(file)) { load() }

    enum class Sound { NONE, MP3, /** jiný formát, přehrát jde jen z celého souboru */ OTHER }

    private class Index(val time: LongArray, val at: LongArray, val len: IntArray) {
        fun bigger() = Index(time.copyOf(time.size * 2), at.copyOf(at.size * 2), len.copyOf(len.size * 2))
    }
    @Volatile private var index = Index(LongArray(512), LongArray(512), IntArray(512))
    @Volatile private var channel: FileChannel? = null
    @Volatile private var closed = false
    @Volatile private var scale = 1.0
    @Volatile private var hasMp3 = false

    /** Kolik snímků už je přečtených. */
    @Volatile var size = 0; private set
    /** Víc už toho nebude: je to celé, nebo se to načíst nepovedlo ([error]). */
    @Volatile var complete = false; private set
    val error: Throwable? get() = source.error
    /** Délka záznamu, 0 = ještě se neví. */
    @Volatile var durationMs = 0L; private set
    /** Zvuk tu je, ale v jiném formátu než MP3. */
    @Volatile var otherAudio = false; private set
    /** Zvuk jako MP3; prázdný, když v záznamu není. */
    val sound = GrowingBytes()
    val audio: ByteArray get() = sound.toByteArray()
    val file: File get() = source.file!!
    /** Kam až se dá přehrávat. */
    val loadedMs: Long get() = size.let { if (it == 0) 0 else time(it - 1) }
    /** Jak dlouho už se stahuje. */
    val loadingMs: Long get() = source.ms

    /** Kdy se snímek ukáže (ms od začátku). */
    fun time(i: Int): Long = (index.time[i] * scale).toLong()
    val times: LongArray get() = LongArray(size, ::time)

    /** Snímek, který je vidět v čase [ms]. */
    fun indexAt(ms: Long): Int {
        var a = 0; var b = size - 1
        while (a < b) { val m = (a + b + 1) / 2; if (time(m) <= ms) a = m else b = m - 1 }
        return a
    }

    /** Snímek jako JPEG, nebo null, když už ho přečíst nejde (zavřeno, poškozený soubor). */
    fun jpeg(i: Int): ByteArray? = try {
        val x = index
        ByteBuffer.allocate(x.len[i]).also { channel!!.readFully(it, x.at[i]) }.array()
    } catch (e: IOException) { null }

    /** Čeká na začátek záznamu a zjistí, jaký má zvuk; null = není tu nic k přehrání. */
    suspend fun begin(): Sound? {
        while (true) {
            val all = complete
            when {
                size == 0 -> if (all) return null
                otherAudio -> if (all) return if (error == null) Sound.OTHER else Sound.NONE
                sound.size > 0 -> return Sound.MP3
                all || !hasMp3 -> return Sound.NONE
            }
            delay(15)
        }
    }

    /** Čte soubor až do konce, na to, co ještě nepřišlo, čeká. Skončí, když [go] řekne, že už to není potřeba. */
    fun load(go: () -> Boolean = { true }) {
        try {
            if (!source.await(1) { !closed && go() }) return
            val ch = try { source.open() } catch (e: IOException) { return }     // stahování spadlo a soubor už není
            channel = ch
            if (closed) ch.close()
            val coming = Coming(ch) { !closed && go() }
            val src = coming.buffer()
            val r = MkvMjpegReader(src, keepAudio = true)
            // poškozený konec souboru = co se přečetlo, to se přehraje
            while (runCatching { r.next { time, len ->
                    val start = coming.pos - src.buffer.size
                    src.skip(len)
                    tell(r)                                  // o zvuku se musí vědět dřív než o prvním snímku
                    add(time, start, len.toInt())
                } }.getOrNull() != null) Unit
            tell(r)
            val span = if (size > 0) index.time[size - 1] else 0
            durationMs = (r.durationMs ?: 0).let { if (it > 0) it else r.lastMs }
            // Staré klipy mají obraz „zrychlený“ (fps při ukládání ≠ skutečné), délka podle zvuku je správně.
            val avg = if (size > 1) span / (size - 1) else 0
            if (span > 0 && span + avg < durationMs * 0.9 && error == null) scale = durationMs.toDouble() / (span + avg)
        } finally { complete = true; sound.finish() }
    }

    private fun add(time: Long, at: Long, len: Int) {
        val n = size
        if (n == index.time.size) index = index.bigger()
        index.time[n] = time; index.at[n] = at; index.len[n] = len
        size = n + 1
    }

    private fun tell(r: MkvMjpegReader) {
        otherAudio = r.otherAudio; hasMp3 = r.hasMp3
        if (durationMs == 0L) durationMs = r.durationMs ?: 0
        if (r.audio.size > 0) sound.append(r.audio.readByteArray())
    }

    override fun close() { closed = true; channel?.close(); sound.finish() }

    private fun FileChannel.readFully(to: ByteBuffer, from: Long) {
        while (to.hasRemaining()) if (read(to, from + to.position()) < 0) throw IOException("konec souboru")
        to.flip()
    }

    /** Soubor od začátku; čtení čeká, až další část dorazí. */
    private inner class Coming(private val ch: FileChannel, private val go: () -> Boolean) : Source {
        var pos = 0L; private set
        override fun read(sink: Buffer, byteCount: Long): Long {
            if (!source.await(pos + 1, go)) { source.error?.let { throw IOException(it) }; if (!go()) throw IOException("zavřeno"); return -1 }
            val b = ByteBuffer.allocate(minOf(byteCount, source.length - pos).toInt())
            ch.readFully(b, pos)
            pos += b.remaining()
            return sink.write(b).toLong()
        }
        override fun timeout() = Timeout.NONE
        override fun close() = Unit
    }

    companion object {
        /**
         * Jde záznam, který se teprve stahuje, přehrávat z [pos], aniž by se za chvíli zase zastavil? [loaded] = kam až je
         * stažený, [loading] = jak dlouho se už stahuje (vše v ms). Co právě hraje ([playing]), hraje, dokud je z čeho.
         */
        fun enough(pos: Long, loaded: Long, duration: Long, loading: Long, playing: Boolean): Boolean {
            val ahead = loaded - pos
            if (playing) return ahead > 200
            if (ahead < 700) return false
            val speed = loaded.toDouble() / loading.coerceAtLeast(1)
            return (duration - loaded) / speed <= (duration - pos) * 0.9
        }
    }
}
