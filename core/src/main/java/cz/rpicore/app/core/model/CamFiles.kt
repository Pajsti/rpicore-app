package cz.rpicore.app.core.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Jeden záznam kamery na časové ose (klip při pohybu, segment nepřetržitého nahrávání, ruční nahrávka, snímek). */
data class CamItem(
    val name: String, val path: String, val kind: Kind,
    val startMs: Long, val endMs: Long, val size: Long, val sizeStr: String,
) {
    enum class Kind(val label: String) { CLIP("Pohyb"), SEGMENT("Nahrávání"), MANUAL("Ruční záznam"), SNAPSHOT("Snímek") }
    val isVideo get() = kind != Kind.SNAPSHOT
    val durationMs get() = endMs - startMs
    fun day(zone: ZoneId = ZoneId.systemDefault()): LocalDate = java.time.Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
}

/**
 * Soubory kamery → položky časové osy. Čas začátku je v názvu (`clip_YYYYMMDD_HHMMSS.mkv`, lokální čas Pi),
 * konec odhadne `mtime` (soubor se dopisuje až do konce záznamu).
 */
object CamFiles {
    private val RX = Regex("""^(clip|rec|manual|snap)_(\d{8})_(\d{6})""")

    fun parseTime(name: String, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val m = RX.find(name) ?: return null
        val (d, t) = m.destructured.let { it.component2() to it.component3() }
        return runCatching {
            LocalDateTime.of(d.take(4).toInt(), d.substring(4, 6).toInt(), d.substring(6, 8).toInt(),
                t.take(2).toInt(), t.substring(2, 4).toInt(), t.substring(4, 6).toInt()).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }

    /** [files] = položky z `/api/files` (name, path, size, size_str, mtime). */
    fun parse(files: List<Map<String, Any?>>, zone: ZoneId = ZoneId.systemDefault()): List<CamItem> = files.mapNotNull { f ->
        val name = f["name"] as? String ?: return@mapNotNull null
        if (".tmp" in name) return@mapNotNull null
        val prefix = RX.find(name)?.groupValues?.get(1) ?: return@mapNotNull null
        val start = parseTime(name, zone) ?: return@mapNotNull null
        val kind = when (prefix) { "clip" -> CamItem.Kind.CLIP; "rec" -> CamItem.Kind.SEGMENT; "manual" -> CamItem.Kind.MANUAL; else -> CamItem.Kind.SNAPSHOT }
        val mtime = ((f["mtime"] as? Number)?.toDouble()?.times(1000))?.toLong()
        val end = if (kind == CamItem.Kind.SNAPSHOT) start
            else (mtime ?: (start + 30_000)).coerceIn(start + 1_000, start + 3 * 3600_000L)
        CamItem(name, f["path"] as? String ?: name, kind, start, end, (f["size"] as? Number)?.toLong() ?: 0, f["size_str"] as? String ?: "")
    }.sortedBy { it.startMs }

    /** Snímek patří ke klipu, pokud vznikl během něj (pohyb → snímek + klip ve stejnou sekundu). */
    fun snapshotFor(video: CamItem, snaps: List<CamItem>): CamItem? =
        snaps.firstOrNull { it.startMs in (video.startMs - 2_000)..video.endMs }
}
