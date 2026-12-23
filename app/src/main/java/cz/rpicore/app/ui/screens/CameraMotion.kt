package cz.rpicore.app.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.media.ClipFile
import java.util.BitSet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kde se v záznamu hýbe obraz. Stejný výpočet jako detektor na Pi (`camera/zones.py`): obraz zmenšený na
 * mřížku se porovná s obrazem o půl sekundy starším a pohyb je, když se mění asi vteřinu v kuse. Počítá se v telefonu ze snímků přehrávaného záznamu
 * a kreslí se jen přes obraz, soubor se nemění. Funguje proto i na starších záznamech.
 */
object MotionMap {
    const val W = 80
    const val BACK_MS = 450L
    /** Místa blíž než tolik buněk se spojí do jednoho rámečku. */
    private const val JOIN = 2

    /** Rámeček v 0..1 šířky a výšky obrazu. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun gridHeight(w: Int, h: Int) = max(8, (W.toDouble() * h / max(1, w)).roundToInt())

    /** Obraz (ARGB) → průměrný jas v mřížce [W] × [gh]. */
    fun luma(px: IntArray, w: Int, h: Int, gh: Int): IntArray = IntArray(W * gh) { i ->
        val x0 = i % W * w / W
        val y0 = i / W * h / gh
        val x1 = max(x0 + 1, (i % W + 1) * w / W)
        val y1 = max(y0 + 1, (i / W + 1) * h / gh)
        var sum = 0L
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = px[y * w + x]
            sum += 299L * (p shr 16 and 0xFF) + 587L * (p shr 8 and 0xFF) + 114L * (p and 0xFF)
        }
        (sum / ((x1 - x0) * (y1 - y0) * 1000L)).toInt()
    }

    /** Které buňky se hlídají (bez hlídané oblasti celý obraz, vynechané se vždy vyříznou). */
    fun mask(zones: List<Zone>, gh: Int): BooleanArray {
        val (ignore, watch) = zones.partition { it.ignore }
        return BooleanArray(W * gh) { i ->
            val x = (i % W + 0.5f) / W
            val y = (i / W + 0.5f) / gh
            (watch.isEmpty() || watch.any { inside(x, y, it.points) }) && ignore.none { inside(x, y, it.points) }
        }
    }

    private fun inside(x: Float, y: Float, p: List<Zone.Pt>): Boolean {
        var hit = false
        var a = p.last()
        for (b in p) {
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) hit = !hit
            a = b
        }
        return hit
    }

    /** Změněné buňky, nebo null, když je jich tak málo, že by Pi pohyb nehlásilo. */
    fun changed(cur: IntArray, ref: IntArray, mask: BooleanArray, sensitivity: Double): BitSet? {
        val s = sensitivity.coerceIn(1.0, 100.0)
        // posun jasu celého obrazu (automatická expozice) není pohyb
        val mid = IntArray((cur.size + 6) / 7) { cur[it * 7] - ref[it * 7] }.also { it.sort() }.let { it[it.size / 2] }
        val limit = 6 + (100 - s) * 0.25
        val out = BitSet(cur.size)
        var watched = 0
        for (i in cur.indices) {
            if (!mask[i]) continue
            watched++
            // přepálené místo mohlo ztmavnout na cokoli
            if (!(mid < 0 && ref[i] >= 250) && abs(cur[i] - (ref[i] + mid).coerceIn(0, 255)) > limit) out.set(i)
        }
        return out.takeIf { it.cardinality() >= max(3, (watched * (100 - s) * 0.0003).toInt()) }
    }

    /** Změněné buňky → rámečky kolem souvislých míst (bez osamělých bodů a bez skoro prázdných rámečků). */
    fun boxes(cells: BitSet, gh: Int): List<Box> {
        val left = cells.clone() as BitSet
        val out = mutableListOf<Box>()
        while (!left.isEmpty) {
            val start = left.nextSetBit(0)
            left.clear(start)
            val todo = ArrayDeque(listOf(start))
            var n = 0; var l = W; var t = gh; var r = 0; var b = 0
            while (todo.isNotEmpty()) {
                val i = todo.removeLast()
                val x = i % W; val y = i / W
                n++; l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y)
                for (yy in max(0, y - JOIN)..min(gh - 1, y + JOIN)) for (xx in max(0, x - JOIN)..min(W - 1, x + JOIN)) {
                    val k = yy * W + xx
                    if (left[k]) { left.clear(k); todo += k }
                }
            }
            if (n >= 3 && n * 4 >= (r - l + 1) * (b - t + 1)) out += Box(l.toFloat() / W, t.toFloat() / gh, (r + 1f) / W, (b + 1f) / gh)
        }
        return out
    }
}

/** Pohyb v jednom snímku záznamu. */
class MotionAt(val cells: BitSet, val gh: Int) { val boxes by lazy { MotionMap.boxes(cells, gh) } }

/**
 * Prochází snímky jdoucí po sobě a hlásí pohyb jako Pi (`MotionRule` v zones.py): obraz se musí měnit pořád,
 * v [HITS] z posledních [CHECKS] kontrol. Rozsvícené světlo nebo skok automatické expozice změní dvě až tři.
 */
class MotionScan(private val mask: BooleanArray, private val gh: Int, private val sensitivity: Double) {
    private class Waiting(val i: Int, val timeMs: Long, val at: MotionAt)

    private val past = ArrayDeque<Pair<Long, IntArray>>()
    private val waiting = ArrayDeque<Waiting>()
    private val checked = ArrayDeque<IntArray>()
    private val hits = ArrayDeque<Pair<Long, Boolean>>()
    private var due = 0L

    /** Dívalo by se Pi na snímek v tomhle čase? */
    fun isCheck(timeMs: Long) = timeMs >= due

    /** Vrací snímky, u kterých je teď jisté, že je v nich pohyb: tenhle a pár předchozích. */
    fun next(i: Int, timeMs: Long, grid: IntArray): Map<Int, MotionAt> {
        // co se hýbe, se počítá v každém snímku, ať zvýraznění jde plynule s obrazem
        val until = timeMs - MotionMap.BACK_MS
        while (past.size > 1 && past[1].first <= until) past.removeFirst()
        past.firstOrNull()?.takeIf { it.first <= until }?.let { MotionMap.changed(grid, it.second, mask, sensitivity) }
            ?.let { waiting += Waiting(i, timeMs, MotionAt(it, gh)) }
        past += timeMs to grid
        if (!isCheck(timeMs)) return emptyMap()
        due = timeMs + CHECK_MS
        if (checked.size == 2) {
            hits += timeMs to (MotionMap.changed(grid, checked.removeFirst(), mask, sensitivity) != null)
            if (hits.size > CHECKS) hits.removeFirst()
        }
        checked += grid
        if (hits.lastOrNull()?.second == true && hits.count { it.second } >= HITS)
            return waiting.associate { it.i to it.at }.also { waiting.clear() }
        while (waiting.isNotEmpty() && waiting.first().timeMs < (hits.firstOrNull()?.first ?: 0)) waiting.removeFirst()
        return emptyMap()
    }

    private companion object {
        const val CHECK_MS = 225L
        const val CHECKS = 6
        const val HITS = 5
    }
}

/** Delší záznam se neprochází snímek po snímku, ale jen tak často, jak se dívá Pi. */
private const val MAX_FRAMES = 4000

/** Projde celý záznam; [onFrame] dostane číslo právě prohlédnutého snímku a snímky, ve kterých se našel pohyb. */
fun findMotion(clip: ClipFile, zones: List<Zone>, sensitivity: Double, onFrame: (Int, Map<Int, MotionAt>) -> Unit) {
    val opts = BitmapFactory.Options()
    var scan: MotionScan? = null
    var gh = 0
    for (i in 0 until clip.size) {
        val time = clip.times[i]
        if (clip.size > MAX_FRAMES && scan?.isCheck(time) == false) continue
        val jpeg = clip.jpeg(i) ?: continue
        val s = scan ?: run {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts.apply { inJustDecodeBounds = true })
            opts.inJustDecodeBounds = false
            if (opts.outWidth <= 0) return@run null               // poškozený snímek
            gh = MotionMap.gridHeight(opts.outWidth, opts.outHeight)
            // zmenšení přímo při dekódování JPEG je rychlé (Pi dělá totéž)
            opts.inSampleSize = listOf(8, 4, 2, 1).first { opts.outWidth / it >= MotionMap.W || it == 1 }
            MotionScan(MotionMap.mask(zones, gh), gh, sensitivity).also { scan = it }
        } ?: continue
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: continue
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        onFrame(i, s.next(i, time, MotionMap.luma(px, b.width, b.height, gh)))
        b.recycle()
    }
}

val MotionColor = Color(0xFFFFB020)

/** [aspect] = poměr stran obrazu; ten je v ploše vystředěný (ContentScale.Fit). */
fun DrawScope.drawMotion(m: MotionAt, aspect: Float) {
    val w = min(size.width, size.height * aspect)
    val h = w / aspect
    val o = Offset((size.width - w) / 2, (size.height - h) / 2)
    val cell = Size(w / MotionMap.W, h / m.gh)
    var i = m.cells.nextSetBit(0)
    while (i >= 0) {
        drawRect(MotionColor.copy(alpha = .35f), o + Offset(i % MotionMap.W * cell.width, i / MotionMap.W * cell.height), cell)
        i = m.cells.nextSetBit(i + 1)
    }
    m.boxes.forEach { b ->
        drawRoundRect(MotionColor, o + Offset(b.left * w, b.top * h), Size((b.right - b.left) * w, (b.bottom - b.top) * h),
            CornerRadius(4.dp.toPx()), Stroke(2.dp.toPx()))
    }
}
