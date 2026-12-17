package cz.rpicore.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.rpicore.app.ui.i18n.tr
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** One measurement from `utility.get_climate_history`: [ts, temperature, humidity, pressure]. */
data class ClimPoint(val ts: Long, val v: List<Double?>)

private data class Series(val idx: Int, val name: String, val unit: String, val decimals: Int, val minSpan: Double, val color: Color)

private fun niceStep(span: Double): Double {
    val raw = span / 3
    val p = 10.0.pow(floor(log10(raw)))
    val m = raw / p
    return (if (m <= 1) 1.0 else if (m <= 2) 2.0 else if (m <= 5) 5.0 else 10.0) * p
}

private fun fmtNum(v: Double, d: Int) = String.format(cz.rpicore.app.core.i18n.I18n.locale, "%.${d}f", v)
private fun hhmm(ts: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ts * 1000 }
    return "${c.get(Calendar.HOUR_OF_DAY)}:${c.get(Calendar.MINUTE).toString().padStart(2, '0')}"
}

/**
 * Temperature, humidity and pressure over the last [rangeH] hours as three stacked charts with a
 * shared time axis (like the WebUI "Grafy" view). Drag or tap to read all three values at a moment.
 */
@Composable
fun ClimateCharts(points: List<ClimPoint>, rangeH: Int, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val series = listOf(
        Series(0, tr("Teplota"), "°C", 1, 1.0, if (dark) Color(0xFFF08A4B) else Color(0xFFC4561D)),
        Series(1, tr("Vlhkost"), "%", 0, 6.0, if (dark) Color(0xFF4AA3FF) else Color(0xFF1672E6)),
        Series(2, tr("Tlak"), "hPa", 0, 3.0, if (dark) Color(0xFFB39DDB) else Color(0xFF6A55B0)),
    )
    val now = System.currentTimeMillis() / 1000
    val t0 = now - rangeH * 3600L
    val pts = remember(points, rangeH, now / 60) { points.filter { it.ts >= t0 } }
    var scrubTs by remember(rangeH) { mutableStateOf<Long?>(null) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val note = when {
            pts.isEmpty() -> tr("Za tento úsek zatím nejsou data.")
            pts.first().ts - t0 > 1800 -> tr("Data od %s (od spuštění RPi), měření každých 5 min.").format(hhmm(pts.first().ts))
            else -> tr("Měření každých 5 min.")
        }
        // readout of the scrubbed moment (or the latest values)
        val at = scrubTs?.let { s -> pts.minByOrNull { kotlin.math.abs(it.ts - s) } }
        Text(
            if (at != null) hhmm(at.ts) + "  ·  " + series.joinToString("  ·  ") { s -> at.v.getOrNull(s.idx)?.let { fmtNum(it, s.decimals) + " " + s.unit } ?: "—" }
            else note,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        series.forEach { s ->
            val vals = pts.mapNotNull { it.v.getOrNull(s.idx) }
            val cur = vals.lastOrNull()
            Row(verticalAlignment = Alignment.Bottom) {
                Text(s.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = s.color, modifier = Modifier.weight(1f))
                Text(cur?.let { fmtNum(it, s.decimals) } ?: "—", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(" " + s.unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp))
            }
            Chart(pts, s, t0, now, rangeH, scrubTs, { scrubTs = it }, vals)
        }
    }
}

@Composable
private fun Chart(pts: List<ClimPoint>, s: Series, t0: Long, t1: Long, rangeH: Int, scrubTs: Long?, onScrub: (Long?) -> Unit, vals: List<Double>) {
    val tm = rememberTextMeasurer()
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f)
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val labelStyle = TextStyle(fontSize = 11.sp, color = axisColor)
    val desc = if (vals.isEmpty()) s.name else "${s.name}: ${fmtNum(vals.min(), s.decimals)} – ${fmtNum(vals.max(), s.decimals)} ${s.unit}"
    Canvas(
        Modifier.fillMaxWidth().height(118.dp)
            .semantics { contentDescription = desc }
            .pointerInput(t0, t1) {
                val left = 44.dp.toPx(); val right = 8.dp.toPx()
                fun tsAt(x: Float) = t0 + ((x - left) / (size.width - left - right)).coerceIn(0f, 1f).let { (it * (t1 - t0)).toLong() }
                detectTapGestures(onPress = { o -> onScrub(tsAt(o.x)); tryAwaitRelease(); onScrub(null) })
            }
            .pointerInput(t0, t1) {
                val left = 44.dp.toPx(); val right = 8.dp.toPx()
                fun tsAt(x: Float) = t0 + ((x - left) / (size.width - left - right)).coerceIn(0f, 1f).let { (it * (t1 - t0)).toLong() }
                detectHorizontalDragGestures(onDragEnd = { onScrub(null) }, onDragCancel = { onScrub(null) }) { ch, _ -> onScrub(tsAt(ch.position.x)) }
            }
    ) {
        val L = 44.dp.toPx(); val R = 8.dp.toPx(); val T = 6.dp.toPx(); val B = 20.dp.toPx()
        val pw = size.width - L - R; val ph = size.height - T - B
        fun X(t: Long) = L + (t - t0).toFloat() / (t1 - t0) * pw
        // hour ticks
        val stepH = if (rangeH <= 6) 1 else if (size.width < 560.dp.toPx()) 6 else 3
        val c = Calendar.getInstance().apply { timeInMillis = t0 * 1000; set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        while (c.timeInMillis / 1000 < t0 + 600 || c.get(Calendar.HOUR_OF_DAY) % stepH != 0) c.add(Calendar.HOUR_OF_DAY, 1)
        val ticks = buildList { while (c.timeInMillis / 1000 <= t1) { add(c.timeInMillis / 1000); c.add(Calendar.HOUR_OF_DAY, stepH) } }
        ticks.forEach { t ->
            drawLine(gridColor, Offset(X(t), T), Offset(X(t), T + ph), 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
            drawLabel(tm, hhmm(t), labelStyle, X(t), size.height - 2f, center = true)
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
        // line + soft area, broken where measurements are missing (gap > 15 min)
        val line = Path(); val area = Path()
        var prev: Long? = null; var segStart: Float? = null; var lastX = 0f
        fun closeArea() { segStart?.let { area.lineTo(lastX, T + ph); area.lineTo(it, T + ph); area.close() }; segStart = null }
        for (p in pts) {
            val y0 = p.v.getOrNull(s.idx)
            if (y0 == null) { prev = null; closeArea(); continue }
            val x = X(p.ts); val y = Y(y0)
            if (prev == null || p.ts - prev!! >= 900) { closeArea(); line.moveTo(x, y); area.moveTo(x, y); segStart = x } else { line.lineTo(x, y); area.lineTo(x, y) }
            lastX = x; prev = p.ts
        }
        closeArea()
        drawPath(area, s.color.copy(alpha = .12f))
        drawPath(line, s.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        // scrub marker
        scrubTs?.let { ts ->
            val near = pts.filter { it.v.getOrNull(s.idx) != null }.minByOrNull { kotlin.math.abs(it.ts - ts) } ?: return@let
            val x = X(near.ts); val y = Y(near.v[s.idx]!!)
            drawLine(axisColor.copy(alpha = .7f), Offset(x, T), Offset(x, T + ph), 1.5f)
            drawCircle(surface, 6.dp.toPx(), Offset(x, y)); drawCircle(s.color, 4.dp.toPx(), Offset(x, y))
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
