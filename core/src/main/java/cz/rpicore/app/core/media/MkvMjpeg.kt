package cz.rpicore.app.core.media

import okio.BufferedSource
import java.io.EOFException

/**
 * Streamový čtenář snímků z Matroska souboru s videem **V_MJPEG** (tak nahrává kamera rpicore: `-vcodec copy`).
 * Android MJPEG neumí dekódovat přes MediaCodec, každý blok je ale samostatný JPEG → stačí ho vytáhnout
 * a dekódovat přes BitmapFactory. Čte postupně (bez Range/seeku), zvukovou stopu přeskakuje.
 */
class MkvMjpegReader(private val src: BufferedSource) {
    data class Frame(val timeMs: Long, val jpeg: ByteArray)

    var durationMs: Long? = null; private set
    private var timecodeScale = 1_000_000L      // ns na jednotku
    private var videoTrack: Long? = null
    private var entryNum: Long? = null
    private var entryCodec: String? = null
    private var clusterTc = 0L

    /** Další snímek videa, nebo null na konci souboru. */
    fun next(): Frame? {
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
                    src.readByte() // flags (MJPEG nepoužívá lacing)
                    val dataLen = size - tLen - 3
                    if (dataLen < 0) throw EOFException("poškozený blok")
                    if (track == videoTrack) return Frame((clusterTc + rel) * timecodeScale / 1_000_000, src.readByteArray(dataLen))
                    src.skip(dataLen)
                }
                else -> if (size == UNKNOWN) Unit else src.skip(size)
            }
        }
    }

    private fun resolveTrack() {
        if (videoTrack == null && entryCodec == "V_MJPEG" && entryNum != null) videoTrack = entryNum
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
