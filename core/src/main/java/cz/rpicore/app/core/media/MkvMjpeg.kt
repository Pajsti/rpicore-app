package cz.rpicore.app.core.media

import okio.Buffer
import okio.BufferedSource
import java.io.EOFException

/**
 * Streamový čtenář snímků z Matroska souboru s videem **V_MJPEG** (tak nahrává kamera rpicore: `-vcodec copy`).
 * Android MJPEG neumí dekódovat přes MediaCodec, každý blok je ale samostatný JPEG → stačí ho vytáhnout
 * a dekódovat přes BitmapFactory. Čte postupně (bez Range/seeku), zvukovou stopu přeskakuje, nebo ji
 * s [keepAudio] cestou odkládá do [audio].
 */
class MkvMjpegReader(private val src: BufferedSource, private val keepAudio: Boolean = false) {
    data class Frame(val timeMs: Long, val jpeg: ByteArray)

    var durationMs: Long? = null; private set
    /** Dosud přečtený zvuk jako souvislé MP3. */
    val audio = Buffer()
    /** V souboru je zvuk, který do [audio] dát nejde (jiný formát než MP3). */
    var otherAudio = false; private set
    /** Čas nejpozdějšího dosud přečteného bloku (obraz i zvuk). */
    var lastMs = 0L; private set
    private var audioTrack: Long? = null
    /** V souboru je zvuk jako MP3 (jeho data můžou přijít později). */
    val hasMp3 get() = audioTrack != null
    private var timecodeScale = 1_000_000L      // ns na jednotku
    private var videoTrack: Long? = null
    private var entryNum: Long? = null
    private var entryCodec: String? = null
    private var clusterTc = 0L

    /** Další snímek videa, nebo null na konci souboru. */
    fun next(): Frame? = next { timeMs, size -> Frame(timeMs, src.readByteArray(size)) }

    /** Najde další snímek. [take] dostane jeho čas a délku a musí ho ze zdroje celý přečíst, nebo přeskočit. */
    fun <T : Any> next(take: (timeMs: Long, size: Long) -> T): T? {
        while (true) {
            val id = readId() ?: return null
            val size = readSize()
            when (id) {
                SEGMENT, CLUSTER, TRACKS, BLOCK_GROUP, INFO -> Unit            // master → číst děti
                TRACK_ENTRY -> { entryNum = null; entryCodec = null }
                TIMECODE_SCALE -> timecodeScale = readUInt(size)
                DURATION -> { val d = readFloat(size); durationMs = (d * timecodeScale / 1_000_000.0).toLong() }
                TRACK_NUMBER -> { entryNum = readUInt(size); resolveTrack() }
                CODEC_ID -> { entryCodec = src.readUtf8(size).trimEnd('\u0000'); resolveTrack() }
                CLUSTER_TIMECODE -> clusterTc = readUInt(size)
                SIMPLE_BLOCK, BLOCK -> {
                    val (track, tLen) = readVint()
                    val rel = src.readShort().toLong()
                    val lacing = src.readByte().toInt() and 0x06      // víc rámců v bloku; ffmpeg to nepoužívá
                    val dataLen = size - tLen - 3
                    if (dataLen < 0) throw EOFException("poškozený blok")
                    val timeMs = (clusterTc + rel) * timecodeScale / 1_000_000
                    lastMs = maxOf(lastMs, timeMs)
                    if (track == videoTrack) return take(timeMs, dataLen)
                    if (keepAudio && track == audioTrack && lacing == 0) audio.write(src, dataLen) else src.skip(dataLen)
                }
                else -> if (size == UNKNOWN) Unit else src.skip(size)
            }
        }
    }

    private fun resolveTrack() {
        val num = entryNum ?: return
        val codec = entryCodec ?: return
        when {
            codec == "V_MJPEG" -> if (videoTrack == null) videoTrack = num
            codec == "A_MPEG/L3" -> if (audioTrack == null) audioTrack = num
            codec.startsWith("A_") -> otherAudio = true
        }
    }

    // ---- EBML

    private fun readId(): Long? {
        if (src.exhausted()) return null
        val first = src.readByte().toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23     // 1..4
        if (len !in 1..4) throw EOFException("neplatné ID")
        var v = first.toLong()
        repeat(len - 1) { v = (v shl 8) or (src.readByte().toLong() and 0xFF) }
        return v
    }

    /** Délka elementu; [UNKNOWN] = „neznámá“ (živě zapisovaný cluster). */
    private fun readSize(): Long {
        val (v, len) = readVint()
        return if (v == (1L shl (7 * len)) - 1) UNKNOWN else v
    }

    /** Vint bez značkovacího bitu → (hodnota, počet bajtů). */
    private fun readVint(): Pair<Long, Int> {
        val first = src.readByte().toInt() and 0xFF
        val len = Integer.numberOfLeadingZeros(first) - 23
        if (len !in 1..8) throw EOFException("neplatný vint")
        var v = (first and (0xFF shr len)).toLong()
        repeat(len - 1) { v = (v shl 8) or (src.readByte().toLong() and 0xFF) }
        return v to len
    }

    private fun readUInt(size: Long): Long { var v = 0L; repeat(size.toInt()) { v = (v shl 8) or (src.readByte().toLong() and 0xFF) }; return v }
    private fun readFloat(size: Long): Double = when (size) {
        4L -> java.lang.Float.intBitsToFloat(src.readInt()).toDouble()
        8L -> java.lang.Double.longBitsToDouble(src.readLong())
        else -> { src.skip(size); 0.0 }
    }

    companion object {
        const val UNKNOWN = -1L
        private const val SEGMENT = 0x18538067L
        private const val INFO = 0x1549A966L
        private const val TIMECODE_SCALE = 0x2AD7B1L
        private const val DURATION = 0x4489L
        private const val TRACKS = 0x1654AE6BL
        private const val TRACK_ENTRY = 0xAEL
        private const val TRACK_NUMBER = 0xD7L
        private const val CODEC_ID = 0x86L
        private const val CLUSTER = 0x1F43B675L
        private const val CLUSTER_TIMECODE = 0xE7L
        private const val BLOCK_GROUP = 0xA0L
        private const val BLOCK = 0xA1L
        private const val SIMPLE_BLOCK = 0xA3L
    }
}
