package cz.rpicore.app.ui.screens

import android.graphics.BitmapFactory
import android.os.Process
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.media.ClipFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.util.BitSet
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kde se v záznamu hýbe obraz. Stejný výpočet jako detektor na Pi (`camera/zones.py`): obraz zmenšený na
 * mřížku se porovná s obrazem o půl sekundy starším. Počítá se v telefonu ze snímků přehrávaného záznamu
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

    /** Sloupce a řádky mřížky, kde je v obraze datum a čas. */
    data class Stamp(val cols: IntRange, val rows: IntRange)

    /**
     * Kde je v obraze [w] × [h] datum a čas, nebo null. Pi hledá pohyb v obraze bez nich, tady by se jako pohyb
     * ukazovaly běžící sekundy. Místo a velikost štítku určuje server (`camera/stamp.py`).
     */
    fun stamp(luma: IntArray, gh: Int, w: Int, h: Int): Stamp? {
        // záznamy z 29. 12. 2026 mají dole proužek přes celou šířku: vpravo je celý černý, vlevo má světlé číslice
        val strip = (1..gh / 10).takeWhile { r -> (W * 3 / 4 until W).all { luma[(gh - r) * W + it] <= 24 } }.size
        if ((gh - strip until gh).any { y -> (0 until W / 4).any { luma[y * W + it] >= 50 } }) return Stamp(0 until W, gh - strip - 1 until gh)
        val k = if (w >= 1000) 2 else 1
        val bottom = h - 16 * k
        val top = bottom / 16 * 16 - if (k == 1) 32 else 48                 // skupiny bloků můžou mít na výšku 16 bodů
        if (top < 0 || 272 * k > w) return null
        // uprostřed výšky jsou číslice, mezi datem a časem černá mezera
        fun cell(x: Int) = luma[(bottom - 12 * k) * gh / h * W + x * k * W / w]
        if (cell(148) > 45 || (0 until 19).count { cell(28 + 12 * it) >= 50 } < 9) return null
        return Stamp(16 * k * W / w..(256 * k * W - 1) / w, top * gh / h..(bottom * gh - 1) / h)
    }

    /** Které buňky se hlídají (bez hlídané oblasti celý obraz, vynechané a [stamp] se vždy vyříznou). */
    fun mask(zones: List<Zone>, gh: Int, stamp: Stamp? = null): BooleanArray {
        val (ignore, watch) = zones.partition { it.ignore }
        return BooleanArray(W * gh) { i ->
            if (stamp != null && i / W in stamp.rows && i % W in stamp.cols) return@BooleanArray false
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

/** Porovnává snímky jdoucí po sobě, každý s posledním aspoň o [MotionMap.BACK_MS] starším. */
class MotionScan(private val mask: BooleanArray, private val gh: Int, private val sensitivity: Double) {
    private val past = ArrayDeque<Pair<Long, IntArray>>()

    fun next(timeMs: Long, grid: IntArray): MotionAt? {
        val until = timeMs - MotionMap.BACK_MS
        while (past.size > 1 && past[1].first <= until) past.removeFirst()
        val ref = past.firstOrNull()?.takeIf { it.first <= until }?.second
        past += timeMs to grid
        return ref?.let { MotionMap.changed(grid, it, mask, sensitivity) }?.let { MotionAt(it, gh) }
    }
}

/** Nastavení detekce, podle kterého se pohyb hledá. */
data class MotionSetup(val zones: List<Zone> = emptyList(), val sensitivity: Double = 25.0) {
    companion object {
        /** [motion] = část `motion` z nastavení kamery. */
        fun of(motion: JsonObject?) = MotionSetup(Zone.parse(motion?.get("zones")), motion?.get("sensitivity").double ?: 25.0)
    }
}

/** Snímky záznamu, který se může teprve stahovat. */
interface Frames {
    val size: Int
    /** Víc jich už nebude. */
    val complete: Boolean
    val durationMs: Long
    fun time(i: Int): Long
    /** Obraz v mřížce, nebo null, když ho přečíst nejde. Volá se z víc vláken najednou. */
    fun grid(i: Int): Grid?

    /** Jas po buňkách a místo, kde je v obraze datum a čas. */
    class Grid(val luma: IntArray, val height: Int, val stamp: () -> MotionMap.Stamp?)
}

/** Víc porovnání se v jednom záznamu nedělá; dlouhé nahrávky se projdou řidčeji. */
private const val MAX_CHECKS = 4000
/** Kolik snímků se připravuje najednou. */
private const val BATCH = 8
/** O kolik smí být přehrávané místo napřed, než se hledání přesune za ním. */
private const val AHEAD_MS = 3_000L

/**
 * Hledá, kde se v záznamu hýbe obraz. Na to, co se ještě nestáhlo, čeká. Když se přehrává jinde ([watching] = číslo
 * snímku), pokračuje nejdřív tam. [report] dostane nově nalezený pohyb a kolik snímků už je prohledaných.
 */
suspend fun findMotion(frames: Frames, setup: MotionSetup, watching: () -> Int, workers: CoroutineDispatcher = Dispatchers.Default,
                       report: (Map<Int, MotionAt>, Int) -> Unit) = coroutineScope {
    val done = BitSet()
    var mask: BooleanArray? = null
    var scan: MotionScan? = null
    var from = 0                                    // odkud se teď jde…
    var i = 0                                       // …a kde to je
    var last: Long? = null
    while (true) {
        val all = frames.complete                   // před počtem snímků, ať se nevynechají ty poslední
        val size = frames.size
        val w = watching()
        val elsewhere = w < size && !done[w] && (w < from || i in 0 until w && frames.time(w) - frames.time(i) > AHEAD_MS)
        if (elsewhere || i >= size || i >= from && done[i]) {
            val next = done.nextClearBit(if (elsewhere) w else 0)
            if (next >= size) { if (all) return@coroutineScope; delay(50); continue }
            if (next != i) {
                from = next; i = next; scan = null; last = null
                // kousek před tím se projde znovu, ať se mají první snímky s čím porovnat
                while (i > 0 && frames.time(i) > frames.time(from) - MotionMap.BACK_MS) i--
            }
        }
        val gap = frames.durationMs / MAX_CHECKS
        val batch = ArrayList<Int>(BATCH)
        while (i < size && batch.size < BATCH && (i < from || !done[i])) {
            val t = frames.time(i)
            if (last.let { it == null || t - it >= gap }) { batch += i; last = t }
            i++
        }
        val grids = batch.map { k -> async(workers) { frames.grid(k) } }.awaitAll()
        val found = HashMap<Int, MotionAt>()
        batch.zip(grids).forEach { (k, g) ->
            if (g == null) return@forEach
            val m = mask ?: MotionMap.mask(setup.zones, g.height, g.stamp()).also { mask = it }
            val s = scan ?: MotionScan(m, g.height, setup.sensitivity).also { scan = it }
            s.next(frames.time(k), g.luma)?.let { if (k >= from) found[k] = it }
        }
        if (i > from) done.set(from, i)
        report(found, done.cardinality())
    }
}

/** Vlákna pro hledání. Přehrávání téhož záznamu má přednost: nechají mu dvě jádra a běží s nižší prioritou. */
private val searchers = max(2, Runtime.getRuntime().availableProcessors() - 2).let { n ->
    ThreadPoolExecutor(n, n, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { job ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND - 1); job.run() }, "motion")
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}

/** Snímky záznamu [clip]. */
private class ClipFrames(private val clip: ClipFile) : Frames {
    override val size get() = clip.size
    override val complete get() = clip.complete
    override val durationMs get() = clip.durationMs
    override fun time(i: Int) = clip.time(i)

    override fun grid(i: Int): Frames.Grid? {
        val jpeg = clip.jpeg(i) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        val w = o.outWidth
        val h = o.outHeight
        if (w <= 0) return null                               // poškozený snímek
        // zmenšení přímo při dekódování JPEG je rychlé (Pi dělá totéž)
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o.apply {
            inJustDecodeBounds = false
            inSampleSize = listOf(8, 4, 2, 1).first { w / it >= MotionMap.W || it == 1 }
        }) ?: return null
        val gh = MotionMap.gridHeight(w, h)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val luma = MotionMap.luma(px, b.width, b.height, gh)
        b.recycle()
        return Frames.Grid(luma, gh) { MotionMap.stamp(luma, gh, w, h) }
    }
}

/** Kde se hýbe obraz v záznamu [clip]. Plní se postupně, jak se snímky stahují a procházejí. */
@Stable
class Motions(private val clip: ClipFile) {
    private val found = ConcurrentSkipListMap<Int, MotionAt>()
    private var news by mutableIntStateOf(0)                    // nově nalezený pohyb se má hned ukázat
    /** Jaká část záznamu už je prohledaná; 1 = celý. */
    var searched by mutableFloatStateOf(0f); private set

    val none: Boolean get() { news; return found.isEmpty() }
    val frames: Set<Int> get() { news; return found.keys }

    /** Pohyb ve snímku [frame]. Zvýraznění po posledním pohybu chvíli zůstane, ať neproblikává. */
    fun at(frame: Int): MotionAt? {
        news
        return found.floorEntry(frame)?.takeIf { clip.time(it.key) >= clip.time(frame) - HOLD_MS }?.value
    }

    fun clear() { found.clear(); searched = 0f; news++ }

    suspend fun search(setup: MotionSetup, watching: () -> Int) {
        clear()
        withContext(searchers) {
            findMotion(ClipFrames(clip), setup, watching, searchers) { new, n ->
                new.values.forEach { it.boxes }                 // rámečky připravit tady, ne až při kreslení
                found += new
                val loaded = if (clip.complete || clip.durationMs <= 0) 1f else (clip.loadedMs.toFloat() / clip.durationMs).coerceAtMost(1f)
                searched = (n.toFloat() / clip.size * loaded).coerceAtMost(.99f)
                news++
            }
        }
        searched = 1f
    }

    private companion object { const val HOLD_MS = 700L }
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
