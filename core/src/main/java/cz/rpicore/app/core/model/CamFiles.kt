package cz.rpicore.app.core.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Jeden záznam kamery na časové ose (klip při pohybu, segment nepřetržitého nahrávání, ruční nahrávka, snímek).
 * [atMs] = čas z názvu. U klipu je to okamžik pohybu a obraz začíná o pár sekund dřív ([startMs]).
 */
data class CamItem(
    val name: String, val path: String, val kind: Kind,
    val startMs: Long, val endMs: Long, val size: Long, val sizeStr: String, val atMs: Long = startMs,
) {
    enum class Kind(val label: String) { CLIP("Pohyb"), SEGMENT("Nahrávání"), MANUAL("Ruční záznam"), SNAPSHOT("Snímek") }
    val isVideo get() = kind != Kind.SNAPSHOT
    val durationMs get() = endMs - startMs
    fun day(zone: ZoneId = PiTime.zone): LocalDate = java.time.Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    /** Jak daleko od záznamu je okamžik [ms]; 0 = záznam ho obsahuje. */
    fun distance(ms: Long): Long = if (ms in startMs..endMs) 0 else minOf(kotlin.math.abs(startMs - ms), kotlin.math.abs(endMs - ms))
}

/**
 * Soubory kamery → položky časové osy. Čas je v názvu (`rec_YYYYMMDD_HHMMSS.mkv`, lokální čas Pi), konec je `mtime`
 * (soubor se dopisuje až do konce záznamu). Klip se jmenuje podle pohybu a obraz v něm začíná [PRE_S] sekund předtím,
 * nebo kolik říká název (`clip_YYYYMMDD_HHMMSS_pre8.mkv`).
 */
object CamFiles {
    private val RX = Regex("""^(clip|rec|manual|snap)_(\d{8})_(\d{6})(?:_pre(\d{1,3}))?""")
    private const val PRE_S = 15L

    fun parseTime(name: String, zone: ZoneId = PiTime.zone): Long? {
        val m = RX.find(name) ?: return null
        val (d, t) = m.destructured.let { it.component2() to it.component3() }
        return runCatching {
            LocalDateTime.of(d.take(4).toInt(), d.substring(4, 6).toInt(), d.substring(6, 8).toInt(),
                t.take(2).toInt(), t.substring(2, 4).toInt(), t.substring(4, 6).toInt()).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /** [files] = položky z `/api/files` (name, path, size, size_str, mtime). */
    fun parse(files: List<Map<String, Any?>>, zone: ZoneId = PiTime.zone): List<CamItem> = files.mapNotNull { f ->
        val name = f["name"] as? String ?: return@mapNotNull null
        if (".tmp" in name) return@mapNotNull null
        val (prefix, _, _, pre) = RX.find(name)?.destructured ?: return@mapNotNull null
        val at = parseTime(name, zone) ?: return@mapNotNull null
        val kind = when (prefix) { "clip" -> CamItem.Kind.CLIP; "rec" -> CamItem.Kind.SEGMENT; "manual" -> CamItem.Kind.MANUAL; else -> CamItem.Kind.SNAPSHOT }
        val mtime = ((f["mtime"] as? Number)?.toDouble()?.times(1000))?.toLong()
        val start = if (kind == CamItem.Kind.CLIP) at - (pre.toLongOrNull() ?: PRE_S) * 1000 else at
        val end = if (kind == CamItem.Kind.SNAPSHOT) at
            else (mtime ?: (at + 30_000)).coerceIn(at + 1_000, at + 3 * 3600_000L)
        CamItem(name, f["path"] as? String ?: name, kind, start, end, (f["size"] as? Number)?.toLong() ?: 0, f["size_str"] as? String ?: "", at)
    }.sortedBy { it.startMs }

    /** Snímek patří ke klipu, pokud vznikl během něj (pohyb → snímek + klip ve stejnou sekundu). */
    fun snapshotFor(video: CamItem, snaps: List<CamItem>): CamItem? =
        snaps.firstOrNull { it.atMs in (video.atMs - 2_000)..video.endMs }
}
