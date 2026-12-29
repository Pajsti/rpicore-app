package cz.rpicore.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.*
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import cz.rpicore.app.core.media.ClipFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

/** Kvalita uloženého nebo sdíleného videa: [perPixel] bitů za sekundu na bod, obraz vysoký nejvýš [maxHeight]. */
enum class Quality(val label: String, val hint: String, private val perPixel: Int, private val maxHeight: Int) {
    ORIGINAL("Původní", "Nejlepší obraz, největší soubor.", 8, Int.MAX_VALUE),
    MEDIUM("Střední", "Stejně velký obraz, asi poloviční soubor.", 4, Int.MAX_VALUE),
    SMALL("Malá", "Menší obraz a nejmenší soubor, hodí se do zpráv.", 2, 360);

    /** Zašuměný obraz z webkamery potřebuje víc, než se běžně doporučuje; půlminutový klip má v původní kvalitě asi 9 MB. */
    internal fun bitRate(w: Int, h: Int) = (w * h * perPixel).coerceIn(perPixel * 60_000, perPixel * 2_000_000)

    /** Velikost videa z obrazu [w] × [h], poměr stran zůstává a obě čísla jsou sudá. */
    internal fun size(w: Int, h: Int) = if (h <= maxHeight) w to h else ((w.toLong() * maxHeight / h).toInt() and 1.inv()) to maxHeight
}

/**
 * Záznam kamery → MP4. Kamera ukládá obraz jako řadu JPEG a zvuk jako MP3 v MKV, což galerie ani jiné aplikace
 * nepřehrají; H.264 a AAC v MP4 přehraje všechno. Převádí se v telefonu, časy snímků zůstávají přesné.
 */
class ClipToMp4(private val clip: ClipFile, private val quality: Quality = Quality.ORIGINAL) {
    /** Zapíše [to]. [onProgress] dostává 0..1 a výjimkou převod přeruší. Vrací false, když se zvuk převést nepodařilo. */
    fun write(to: File, onProgress: (Float) -> Unit): Boolean {
        val from = (0 until clip.size).firstNotNullOfOrNull { i -> clip.jpeg(i)?.let(::sizeOf) } ?: throw IOException("Záznam je prázdný")
        val size = quality.size(from.first, from.second)
        onProgress(0f)
        // obraz + zvuk + rezerva, ať telefon nezůstane úplně plný
        val need = (quality.bitRate(size.first, size.second) + 128_000L) / 8 * (clip.durationMs / 1000) + 20_000_000
        if ((to.absoluteFile.parentFile?.usableSpace ?: Long.MAX_VALUE) < need) throw IOException("V telefonu není dost místa")
        val sound = runCatching { sound { onProgress(0f) } }
        val fps = clip.times.let { t -> (1000f * (t.size - 1) / (t.last() - t.first()).coerceAtLeast(1)).roundToInt().coerceIn(1, 60) }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.first, size.second).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, quality.bitRate(size.first, size.second))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, if (Yuv.hd(size.second)) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_PAL)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            // jinak hardware pracuje jen tak rychle, jak by stačilo živému obrazu; vyšší číslo některé čipy nezvládnou
            setInteger(MediaFormat.KEY_PRIORITY, 1)
            setInteger(MediaFormat.KEY_OPERATING_RATE, 1000)
        }
        // Když hardwarový kodek selže (některé neumí malé rozlišení, i když tvrdí opak), zkusí se další.
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { c ->
            c.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in c.supportedTypes && runCatching { c.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFormatSupported(format) }.getOrDefault(false)
        }.sortedBy { !it.isHardwareAccelerated }
        var failed: Exception = IOException("Telefon neumí uložit video")
        // Bez pevného toku si ho Android u zašuměného obrazu sám zvedne a menší kvalita by ušetřila jen kousek. Hardwarové kodeky
        // o něm často nehlásí, že ho umí; když ho opravdu neumí, převede se to bez něj.
        val fixed = MediaFormat(format).apply { setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) }
        val formats = if (quality == Quality.ORIGINAL) listOf(format) else listOf(fixed, format)
        for (c in codecs) for (f in formats) try {
            video(MediaCodec.createByCodecName(c.name), f, from, size, sound.getOrNull(), to, onProgress)
            return sound.isSuccess
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = e }
        throw IOException("Video se nepodařilo převést", failed)
    }

    private fun video(codec: MediaCodec, format: MediaFormat, from: Pair<Int, Int>, size: Pair<Int, Int>, sound: Sound?, to: File, onProgress: (Float) -> Unit) {
        val (w, h) = size
        val mux = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var track = -1; var soundTrack = -1; var next = 0
            /** Zvuk až do času [us], ať jsou obraz a zvuk v souboru u sebe. */
            fun soundTo(us: Long) {
                val s = sound ?: return
                while (next < s.pieces.size && s.pieces[next].timeUs <= us) s.pieces[next++].let { p ->
                    mux.writeSampleData(soundTrack, ByteBuffer.wrap(p.data), MediaCodec.BufferInfo().apply { set(0, p.data.size, p.timeUs, MediaCodec.BUFFER_FLAG_KEY_FRAME) })
                }
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val out = Pushed(codec, { f ->
                track = mux.addTrack(f)
                if (sound != null) soundTrack = mux.addTrack(sound.format)
                mux.start()
            }) { b, info -> soundTo(info.presentationTimeUs); mux.writeSampleData(track, b, info) }
            val yuv = Yuv(w, h)
            val opts = BitmapFactory.Options().apply {
                inMutable = true
                inSampleSize = Integer.highestOneBit(from.second / h)       // velký obraz se zmenší už při čtení
            }
            var bitmap: Bitmap? = null
            var last = -1L
            for (i in 0 until clip.size) {
                onProgress(i.toFloat() / clip.size)
                val jpeg = clip.jpeg(i) ?: continue
                if (sizeOf(jpeg) != from) continue                  // poškozený snímek
                val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts.apply { inBitmap = bitmap }) ?: continue
                bitmap = b
                if (from == size) yuv.set(b)
                else Bitmap.createScaledBitmap(b, w, h, true).let { yuv.set(it); if (it !== b) it.recycle() }
                last = maxOf(clip.times[i] * 1000, last + 1000)     // dva snímky ve stejnou chvíli by soubor zkazily
                out.push(last) { ix -> yuv.copyTo(codec.getInputImage(ix) ?: throw IllegalStateException("getInputImage")); w * h * 3 / 2 }
            }
            out.finish()
            soundTo(Long.MAX_VALUE)
            mux.stop()
        } finally { codec.release(); mux.release() }
    }

    private class Piece(val timeUs: Long, val data: ByteArray)
    private class Sound(val format: MediaFormat, val pieces: List<Piece>)

    /** Zvuk záznamu jako AAC, nebo null, když v něm žádný není. [alive] převod přeruší výjimkou. */
    private fun sound(alive: () -> Unit): Sound? {
        if (clip.audio.isEmpty() && !clip.otherAudio) return null
        val src = MediaExtractor()
        var decoder: MediaCodec? = null; var encoder: MediaCodec? = null
        try {
            if (clip.otherAudio) src.setDataSource(clip.file.path) else src.setDataSource(Bytes(clip.audio))
            val track = (0 until src.trackCount).firstOrNull { src.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return null
            src.selectTrack(track)
            val format = src.getTrackFormat(track)
            val pieces = ArrayList<Piece>()
            var aacFormat: MediaFormat? = null
            var aac: Pushed? = null
            var rate = 0; var frame = 0; var startUs = 0L; var frames = 0L
            val decoded = ByteArrayOutputStream()
            /** Dekodovaný zvuk do AAC, najednou co nejvíc: jeden rámec MP3 má jen setinu sekundy. */
            fun encode() {
                val b = ByteBuffer.wrap(decoded.toByteArray()); decoded.reset()
                while (b.hasRemaining()) aac!!.push(startUs + frames * 1_000_000 / rate) { ix ->
                    val buf = encoder!!.getInputBuffer(ix)!!
                    val n = minOf(buf.remaining() / frame * frame, b.remaining())
                    buf.put(b.array(), b.position(), n); b.position(b.position() + n)
                    frames += n / frame
                    n
                }
            }
            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { decoder = it }
            dec.configure(format, null, null, 0)
            val pcm = Pushed(dec, {}) { b, info ->
                if (aac == null) {
                    val f = dec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    frame = 2 * channels; startUs = info.presentationTimeUs
                    val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { encoder = it }
                    enc.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 64_000 * channels)
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PCM)
                    }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    aac = Pushed(enc, { aacFormat = it }) { out, i -> pieces += Piece(i.presentationTimeUs, ByteArray(i.size).also(out::get)) }
                }
                decoded.write(ByteArray(b.remaining()).also(b::get))
                if (decoded.size() >= PCM) encode()
            }
            while (true) {
                var n = 0
                val at = src.sampleTime
                if (at < 0) break
                alive()
                pcm.push(at) { ix -> n = src.readSampleData(dec.getInputBuffer(ix)!!, 0); n.coerceAtLeast(0) }
                if (n < 0 || !src.advance()) break
            }
            pcm.finish()
            aac?.let { encode(); it.finish() }
            return aacFormat?.takeIf { pieces.isNotEmpty() }?.let { Sound(it, pieces) }
        } finally { decoder?.release(); encoder?.release(); src.release() }
    }

    /** Data v paměti jako soubor pro [MediaExtractor]. */
    private class Bytes(private val b: ByteArray) : MediaDataSource() {
        override fun getSize() = b.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= b.size) return -1
            return minOf(size, b.size - position.toInt()).also { System.arraycopy(b, position.toInt(), buffer, offset, it) }
        }
        override fun close() = Unit
    }

    /** Kodek, do kterého se data strkají po kouskách; co je hotové, předá hned do [out]. */
    private class Pushed(private val codec: MediaCodec, private val onFormat: (MediaFormat) -> Unit, private val out: (ByteBuffer, MediaCodec.BufferInfo) -> Unit) {
        private val info = MediaCodec.BufferInfo()
        private var ended = false
        init { codec.start() }

        /** [fill] naplní vstup s daným číslem a vrátí, kolik bajtů to je. */
        fun push(timeUs: Long, fill: (Int) -> Int) = input { ix -> codec.queueInputBuffer(ix, 0, fill(ix), timeUs, 0) }

        fun finish() {
            input { ix -> codec.queueInputBuffer(ix, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
            waiting { drain(WAIT_US); ended }
        }

        private fun input(use: (Int) -> Unit) = waiting {
            var ix = codec.dequeueInputBuffer(0)
            if (ix < 0) { drain(0); ix = codec.dequeueInputBuffer(WAIT_US) }        // s plným výstupem kodek další vstup nevezme
            if (ix >= 0) use(ix)
            ix >= 0
        }

        private fun waiting(step: () -> Boolean) {
            val until = System.nanoTime() + GIVE_UP_NS
            while (!step()) check(System.nanoTime() < until) { "Kodek neodpovídá" }
        }

        private fun drain(waitUs: Long) {
            var wait = waitUs
            while (!ended) {
                val ix = codec.dequeueOutputBuffer(info, wait)
                if (ix == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) onFormat(codec.outputFormat)
                if (ix == MediaCodec.INFO_TRY_AGAIN_LATER) return
                if (ix >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val b = codec.getOutputBuffer(ix)!!
                        b.position(info.offset).limit(info.offset + info.size)
                        out(b, info)
                    }
                    codec.releaseOutputBuffer(ix, false)
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                }
                wait = 0
            }
        }
    }

    companion object {
        private const val WAIT_US = 2_000L
        /** Po kolika bajtech jde zvuk do AAC. */
        private const val PCM = 16_384
        private const val GIVE_UP_NS = 10_000_000_000L

        /** Rozměry snímku (sudé, jinak to kodek neumí). */
        private fun sizeOf(jpeg: ByteArray): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            return if (o.outWidth > 1 && o.outHeight > 1) (o.outWidth and 1.inv()) to (o.outHeight and 1.inv()) else null
        }
    }
}

/** Čas pořízení [ms] do hlavičky MP4: MediaMuxer tam píše čas převodu a galerie podle něj videa řadí. */
internal fun setMp4Time(f: File, ms: Long) = RandomAccessFile(f, "rw").use { r ->
    var at = 0L
    while (at + 8 <= r.length()) {
        r.seek(at)
        val size = r.readInt().toLong() and 0xffffffffL
        val name = ByteArray(4).also(r::readFully).decodeToString()
        if (name == "moov") { at += 8; continue }           // hlavička je hned první uvnitř
        if (name == "mvhd") {
            val s = ms / 1000 + 2_082_844_800                // sekundy od roku 1904
            if (r.readInt() ushr 24 == 0) repeat(2) { r.writeInt(s.toInt()) } else repeat(2) { r.writeLong(s) }
            return@use
        }
        at += when (size) { 0L -> return@use; 1L -> r.readLong(); else -> size }
    }
}

/** Obraz [w] × [h] (sudé) v YUV 4:2:0 s omezeným rozsahem, jak ho čekají přehrávače (HD v BT.709, menší v BT.601). */
internal class Yuv(private val w: Int, private val h: Int) {
    val y = ByteArray(w * h)
    val u = ByteArray(w * h / 4)
    val v = ByteArray(w * h / 4)
    private var px = IntArray(0)

    // 16.16: jas = 16 + 219/255 · (kr·R + kg·G + kb·B), barvy = 128 ± 112/255 · …
    private val kr = if (hd(h)) .2126 else .299
    private val kb = if (hd(h)) .0722 else .114
    private fun fix(x: Double) = (x * 65536).roundToInt()
    private val yr = fix(kr * 219 / 255); private val yb = fix(kb * 219 / 255); private val yg = fix((1 - kr - kb) * 219 / 255)
    private val ub = fix(112.0 / 255); private val ur = fix(-kr / (1 - kb) * 112 / 255); private val ug = -ub - ur
    private val vr = ub; private val vb = fix(-kb / (1 - kr) * 112 / 255); private val vg = -vr - vb

    fun set(b: Bitmap) {
        if (px.size != b.width * h) px = IntArray(b.width * h)
        b.getPixels(px, 0, b.width, 0, 0, b.width, h)
        set(px, b.width)
    }

    /** [px] = ARGB, [stride] bodů na řádek. */
    fun set(px: IntArray, stride: Int) {
        for (r in 0 until h step 2) {
            val a = r * stride; val yo = r * w
            for (c in 0 until w step 2) {
                var sr = 0; var sg = 0; var sb = 0
                for (k in 0..3) {
                    val row = k shr 1; val col = c + (k and 1)
                    val p = px[a + row * stride + col]
                    val rr = p shr 16 and 255; val gg = p shr 8 and 255; val bb = p and 255
                    y[yo + row * w + col] = ((yr * rr + yg * gg + yb * bb + HALF shr 16) + 16).toByte()
                    sr += rr; sg += gg; sb += bb
                }
                val o = r / 2 * (w / 2) + c / 2
                u[o] = ((ur * sr + ug * sg + ub * sb + 4 * HALF shr 18) + 128).toByte()
                v[o] = ((vr * sr + vg * sg + vb * sb + 4 * HALF shr 18) + 128).toByte()
            }
        }
    }

    fun copyTo(img: Image) {
        put(img.planes[0], y, w, h); put(img.planes[1], u, w / 2, h / 2); put(img.planes[2], v, w / 2, h / 2)
    }

    private fun put(p: Image.Plane, src: ByteArray, w: Int, h: Int) {
        val b = p.buffer
        for (r in 0 until h) {
            var o = r * p.rowStride
            if (p.pixelStride == 1) { b.position(o); b.put(src, r * w, w) }
            else for (c in r * w until (r + 1) * w) { b.put(o, src[c]); o += p.pixelStride }
        }
    }

    companion object {
        private const val HALF = 1 shl 15
        fun hd(h: Int) = h >= 720
    }
}
