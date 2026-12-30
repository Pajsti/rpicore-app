package cz.rpicore.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.rpicore.app.core.json.arr
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.long
import cz.rpicore.app.ui.i18n.tr
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** One measurement from `utility.get_climate_history`: [ts, temperature, humidity, pressure]. */
data class ClimPoint(val ts: Long, val v: List<Double?>)

internal fun climPoint(e: kotlinx.serialization.json.JsonElement): ClimPoint? {
    val a = e.arr ?: return null
    return ClimPoint(a.getOrNull(0).long ?: return null, (1..3).map { a.getOrNull(it).double })
}

/** The measurement closest to [ts], or null where nothing was measured within 20 minutes (same as the WebUI),
 *  or longer when one point stands for more than that ([step], seconds). */
internal fun nearestPoint(points: List<ClimPoint>, ts: Long, step: Long = 300): ClimPoint? =
    points.minByOrNull { abs(it.ts - ts) }?.takeIf { abs(it.ts - ts) <= maxOf(1200L, step * 3 / 2) }

// space for the value labels left of the plot and the margin right of it
private val PLOT_L = 44.dp
private val PLOT_R = 8.dp
private const val HOLD_MS = 180L

private data class Series(val idx: Int, val name: String, val unit: String, val decimals: Int, val minSpan: Double, val color: Color)

private fun niceStep(span: Double): Double {
    val raw = span / 3
    val p = 10.0.pow(floor(log10(raw)))
    val m = raw / p
    return (if (m <= 1) 1.0 else if (m <= 2) 2.0 else if (m <= 5) 5.0 else 10.0) * p
}

private fun fmtNum(v: Double, d: Int) = String.format(cz.rpicore.app.core.i18n.I18n.locale, "%.${d}f", v)
/** Osa je v čase serveru, jako ostatní časy v aplikaci. */
private fun calendar(ms: Long) = Calendar.getInstance(java.util.TimeZone.getTimeZone(cz.rpicore.app.core.model.PiTime.zone)).apply { timeInMillis = ms }
private fun hhmm(ts: Long): String {
    val c = calendar(ts * 1000)
    return "${c.get(Calendar.HOUR_OF_DAY)}:${c.get(Calendar.MINUTE).toString().padStart(2, '0')}"
}
private fun at(ts: Long) = java.time.Instant.ofEpochSecond(ts).atZone(cz.rpicore.app.core.model.PiTime.zone)
private fun day(ts: Long) = cz.rpicore.app.core.i18n.I18n.dayFormat(after = "").format(at(ts))
internal fun dayTime(ts: Long): String = cz.rpicore.app.core.i18n.I18n.dayFormat().format(at(ts))

/** Times for the axis of a picked part of the history, at most [room] of them; true = the label is a date. */
internal fun historyTicks(t0: Long, t1: Long, room: Int, zone: java.time.ZoneId): List<Pair<Long, Boolean>> {
    val hours = (t1 - t0) / 3600.0
    val start = java.time.Instant.ofEpochSecond(t0).atZone(zone)
    val fit = room.coerceAtLeast(2)
    return if (hours / 12 <= fit) {
        val step = listOf(1, 2, 3, 6, 12).firstOrNull { hours / it <= fit } ?: 12
        generateSequence(start.truncatedTo(java.time.temporal.ChronoUnit.HOURS)) { it.plusHours(1) }.takeWhile { it.toEpochSecond() <= t1 }
            .filter { it.toEpochSecond() >= t0 && it.hour % step == 0 }.map { it.toEpochSecond() to (it.hour == 0) }.toList()
    } else {
        // counted from a fixed day, so that the labels don't jump when the window moves
        val step = listOf(1L, 2, 3, 7, 14, 30, 60, 90).firstOrNull { hours / 24 / it <= fit } ?: 180L
        generateSequence(start.toLocalDate()) { it.plusDays(1) }.map { it to it.atStartOfDay(zone).toEpochSecond() }.takeWhile { it.second <= t1 }
            .filter { (d, t) -> t >= t0 && d.toEpochDay() % step == 0L }.map { it.second to true }.toList()
    }
}

/** The last [rangeH] hours. */
@Composable
fun ClimateCharts(points: List<ClimPoint>, rangeH: Int, modifier: Modifier = Modifier) {
    val now = System.currentTimeMillis() / 1000
    val t0 = now - rangeH * 3600L
    val first = points.firstOrNull { it.ts >= t0 }
    ClimateCharts(points, t0, now, rangeH, modifier, note = when {
        first == null -> "Za tento úsek zatím nejsou data."
        first.ts - t0 > 1800 -> "Data od ${hhmm(first.ts)}, měření každých 5 min."
        else -> "Měření každých 5 min."
    })
}

/**
 * Temperature, humidity and pressure between two times as three stacked charts with a shared time axis (like the
 * WebUI "Grafy" view). [rangeH] is the usual range, or null for a picked part of the history: then the labels have
 * dates too. [step] = how many seconds one point stands for. Tap a moment to see its three values in a bubble; it stays
 * there and can be dragged along the time axis. A tap on the marked moment hides it. Swiping up and down
 * still scrolls the page.
 */
@Composable
fun ClimateCharts(points: List<ClimPoint>, t0: Long, t1: Long, rangeH: Int?, modifier: Modifier = Modifier, step: Long = 300, note: String) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val series = listOf(
        Series(0, tr("Teplota"), "°C", 1, 1.0, if (dark) Color(0xFFF08A4B) else Color(0xFFC4561D)),
        Series(1, tr("Vlhkost"), "%", 0, 6.0, if (dark) Color(0xFF4AA3FF) else Color(0xFF1672E6)),
        Series(2, tr("Tlak"), "hPa", 0, 3.0, if (dark) Color(0xFFB39DDB) else Color(0xFF6A55B0)),
    )
    val pts = remember(points, rangeH, t0 / 60, t1 / 60) { points.filter { it.ts in t0..t1 } }
    var scrubTs by remember(rangeH) { mutableStateOf<Long?>(null) }
    val at = scrubTs?.takeIf { it in t0..t1 }?.let { nearestPoint(pts, it, step) }
    // The gesture must not restart when time moves on, so it reads the current values through a state.
    val axis by rememberUpdatedState(Triple(t0, t1, pts))
    val grain by rememberUpdatedState(step)
    val chartTops = remember { mutableStateListOf(0, 0, 0) }
    var row by remember { mutableIntStateOf(0) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(
            Modifier.fillMaxWidth().pointerInput(rangeH) {
                val left = PLOT_L.toPx(); val width = size.width - left - PLOT_R.toPx()
                fun tsAt(x: Float) = axis.let { (a, b, _) -> a + (((x - left) / width).coerceIn(0f, 1f) * (b - a)).toLong() }
                fun xOf(ts: Long) = axis.let { (a, b, _) -> left + (ts - a).toFloat() / (b - a) * width }
                fun pick(x: Float) { scrubTs = nearestPoint(axis.third, tsAt(x), grain)?.ts }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.type == PointerType.Mouse) return@awaitEachGesture        // the mouse only hovers, see below
                    var tap = false
                    // sideways or held = drag, up or down = the page scrolls
                    val drag = withTimeoutOrNull(HOLD_MS) {
                        while (true) {
                            val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                            if (c.isConsumed) return@withTimeoutOrNull false
                            if (!c.pressed) { tap = true; return@withTimeoutOrNull false }
                            val d = c.position - down.position
                            if (abs(d.x) > viewConfiguration.touchSlop && abs(d.x) > abs(d.y)) { c.consume(); return@withTimeoutOrNull true }
                            if (abs(d.y) > viewConfiguration.touchSlop) return@withTimeoutOrNull false
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    } ?: true
                    if (!tap && !drag) return@awaitEachGesture
                    val touched = chartTops.indexOfLast { it <= down.position.y }.coerceAtLeast(0)
                    if (tap) {
                        val marked = scrubTs
                        if (marked != null && abs(xOf(marked) - down.position.x) < 16.dp.toPx()) scrubTs = null
                        else { row = touched; pick(down.position.x) }
                        return@awaitEachGesture
                    }
                    row = touched
                    pick(currentEvent.changes.firstOrNull { it.id == down.id }?.position?.x ?: down.position.x)
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) break
                        pick(c.position.x)
                    }
                }
            }.pointerInput(rangeH) {
                val left = PLOT_L.toPx(); val width = size.width - left - PLOT_R.toPx()
                awaitPointerEventScope {                                             // mouse over the chart, as in the browser
                    while (true) {
                        val e = awaitPointerEvent(); val c = e.changes.first()
                        if (c.type != PointerType.Mouse) continue
                        if (e.type == PointerEventType.Exit) scrubTs = null
                        else if (e.type == PointerEventType.Move || e.type == PointerEventType.Enter) axis.let { (a, b, data) ->
                            row = chartTops.indexOfLast { it <= c.position.y }.coerceAtLeast(0)
                            scrubTs = nearestPoint(data, a + (((c.position.x - left) / width).coerceIn(0f, 1f) * (b - a)).toLong(), grain)?.ts
                        }
                    }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                series.forEach { s ->
                    val vals = pts.mapNotNull { it.v.getOrNull(s.idx) }
                    val cur = vals.lastOrNull()
                    Column(Modifier.onPlaced { chartTops[s.idx] = it.positionInParent().y.roundToInt() }) {
                        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(bottom = 6.dp)) {
                            Text(s.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = s.color, modifier = Modifier.weight(1f))
                            Text(cur?.let { fmtNum(it, s.decimals) } ?: "—", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(" " + s.unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp))
                        }
                        Chart(pts, s, t0, t1, rangeH, step, at, vals)
                    }
                }
            }
            if (at != null) Bubble(at, if (rangeH != null) hhmm(at.ts) else if (step >= 86400) day(at.ts) else dayTime(at.ts), series, Modifier.layout { m, c ->
                val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
                val left = PLOT_L.toPx(); val gap = 12.dp.toPx()
                val x = left + (at.ts - t0).toFloat() / (t1 - t0) * (c.maxWidth - left - PLOT_R.toPx())
                // right of the marked moment, or left of it near the edge; takes no space of its own
                layout(0, 0) {
                    val px = if (x + gap + p.width > c.maxWidth) x - gap - p.width else x + gap
                    p.place(px.roundToInt(), chartTops[row] + 30.dp.roundToPx())
                }
            })
        }
    }
}

/** Time and the three values of the marked moment. */
@Composable
private fun Bubble(at: ClimPoint, time: String, series: List<Series>, modifier: Modifier) {
    val num = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    Surface(modifier, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shadowElevation = 6.dp) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(time, style = num, fontWeight = FontWeight.Bold)
            series.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).background(s.color, CircleShape))
                    Text((at.v.getOrNull(s.idx)?.let { fmtNum(it, s.decimals) } ?: "—") + " " + s.unit, style = num)
                }
            }
        }
    }
}

@Composable
private fun Chart(pts: List<ClimPoint>, s: Series, t0: Long, t1: Long, rangeH: Int?, step: Long, at: ClimPoint?, vals: List<Double>) {
    val tm = rememberTextMeasurer()
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f)
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val labelStyle = TextStyle(fontSize = 11.sp, color = axisColor)
    val desc = if (vals.isEmpty()) s.name else "${s.name}: ${fmtNum(vals.min(), s.decimals)} – ${fmtNum(vals.max(), s.decimals)} ${s.unit}"
    Canvas(
        Modifier.fillMaxWidth().height(118.dp)
            .semantics { contentDescription = desc }
    ) {
        val L = PLOT_L.toPx(); val R = PLOT_R.toPx(); val T = 6.dp.toPx(); val B = 20.dp.toPx()
        val pw = size.width - L - R; val ph = size.height - T - B
        fun X(t: Long) = L + (t - t0).toFloat() / (t1 - t0) * pw
        // hour ticks
        val ticks = if (rangeH == null) historyTicks(t0, t1, (pw / 58.dp.toPx()).toInt(), cz.rpicore.app.core.model.PiTime.zone) else {
            val stepH = if (rangeH <= 6) 1 else if (size.width < 560.dp.toPx()) 6 else 3
            val c = calendar(t0 * 1000).apply { set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            while (c.timeInMillis / 1000 < t0 + 600 || c.get(Calendar.HOUR_OF_DAY) % stepH != 0) c.add(Calendar.HOUR_OF_DAY, 1)
            buildList { while (c.timeInMillis / 1000 <= t1) { add((c.timeInMillis / 1000) to false); c.add(Calendar.HOUR_OF_DAY, stepH) } }
        }
        ticks.forEach { (t, isDay) ->
            drawLine(gridColor, Offset(X(t), T), Offset(X(t), T + ph), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
            drawLabel(tm, if (isDay) day(t) else hhmm(t), labelStyle, X(t), size.height - 2f, center = true)
        }
        if (vals.isEmpty()) return@Canvas
        var lo = vals.min(); var hi = vals.max()
        if (hi - lo < s.minSpan) { val m = (hi + lo) / 2; lo = m - s.minSpan / 2; hi = m + s.minSpan / 2 }
        val st = niceStep(hi - lo); lo = floor(lo / st) * st; hi = ceil(hi / st) * st
        fun Y(v: Double) = T + (1 - ((v - lo) / (hi - lo)).toFloat()) * ph
        val dd = if (st < 1) 1 else 0
        var v = lo
        while (v <= hi + st / 2) {
            drawLine(gridColor, Offset(L, Y(v)), Offset(L + pw, Y(v)), 1f)
            drawLabel(tm, fmtNum(v, dd), labelStyle, L - 6.dp.toPx(), Y(v) + 5.dp.toPx(), alignEnd = true)
            v += st
        }
        // line + soft area, broken where measurements are missing (more than 15 min, or three points)
        val line = Path(); val area = Path()
        var prev: Long? = null; var segStart: Float? = null; var lastX = 0f
        fun closeArea() { segStart?.let { area.lineTo(lastX, T + ph); area.lineTo(it, T + ph); area.close() }; segStart = null }
        for (p in pts) {
            val y0 = p.v.getOrNull(s.idx)
            if (y0 == null) { prev = null; closeArea(); continue }
            val x = X(p.ts); val y = Y(y0)
            if (prev == null || p.ts - prev!! >= maxOf(900L, 3 * step)) { closeArea(); line.moveTo(x, y); area.moveTo(x, y); segStart = x } else { line.lineTo(x, y); area.lineTo(x, y) }
            lastX = x; prev = p.ts
        }
        closeArea()
        drawPath(area, s.color.copy(alpha = .12f))
        drawPath(line, s.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        // the marked moment, a line through all three charts
        if (at != null) {
            val x = X(at.ts)
            drawLine(axisColor.copy(alpha = .7f), Offset(x, T), Offset(x, T + ph), 1.5f)
            at.v.getOrNull(s.idx)?.let { drawCircle(surface, 6.dp.toPx(), Offset(x, Y(it))); drawCircle(s.color, 4.dp.toPx(), Offset(x, Y(it))) }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLabel(
    tm: TextMeasurer, text: String, style: TextStyle, x: Float, baselineY: Float, center: Boolean = false, alignEnd: Boolean = false,
) {
    val r = tm.measure(text, style)
    val left = when { center -> x - r.size.width / 2f; alignEnd -> x - r.size.width; else -> x }
        .coerceIn(0f, (size.width - r.size.width).coerceAtLeast(0f))
    drawText(r, topLeft = Offset(left, baselineY - r.size.height))
}
