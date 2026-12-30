package cz.rpicore.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.arr
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.long
import cz.rpicore.app.core.net.RpiApi
import cz.rpicore.app.core.net.userMessage
import cz.rpicore.app.ui.guard.IconButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.i18n.Icon
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val LENGTHS = listOf(3, 6, 12, 24, 48, 72, 168, 336, 720, 2160, 4380, 8760)

/** The visible part of the stored history, which goes [from]..[now] (seconds). */
internal data class ClimWindow(val t0: Long, val t1: Long, val from: Long, val now: Long) {
    val len get() = t1 - t0
    /** How many 5 minute steps the window can move. */
    val steps get() = ceil((now - from - len).coerceAtLeast(0) / 300.0).toInt()
    /** What to load: three times the visible length, so there is something to show while the slider moves. */
    val load get() = maxOf(from, t0 - len)..minOf(now, t1 + len)
    /** The end of the window to remember; null = it follows the present. */
    fun end(t: Long): Long? = if (t >= now - 150) null else maxOf(from + len, t)
}

/** Lengths in hours to choose from, 0 = everything. */
internal fun climLengths(from: Long, now: Long): List<Int> = LENGTHS.filter { it * 3600L < now - from } + 0

internal fun climWindow(from: Long, now: Long, lenH: Int, end: Long?): ClimWindow {
    val a = minOf(from, now - 3600)
    val len = if (lenH > 0 && lenH * 3600L < now - a) lenH * 3600L else now - a
    val t1 = if (end == null) now else end.coerceIn(a + len, now)
    return ClimWindow(t1 - len, t1, a, now)
}

internal fun climLength(h: Int): String = when {
    h == 0 -> "celá historie"
    h < 24 -> "$h h"
    h == 24 -> "1 den"
    h < 120 -> "${h / 24} dny"
    h <= 720 -> "${h / 24} dní"
    h == 2160 -> "3 měsíce"
    h == 4380 -> "půl roku"
    else -> "1 rok"
}

private class Part(val a: Long, val b: Long, val len: Long, val step: Long, val points: List<ClimPoint>, val at: Long) {
    fun covers(w: ClimWindow) = w.t0 >= a - 1 && w.t1 <= b + 300 && len / 3600 == w.len / 3600
}

/** The thumb rests near the edge of the screen, where a drag would count as the gesture Back. */
private fun Modifier.edgeDrag() = systemGestureExclusion { Rect(-200f, 0f, it.size.width + 200f, it.size.height.toFloat()) }

private suspend fun RpiApi.climateRange(a: Long?, b: Long?, points: Int) = call("utility", "climate_range", a, b, points)

/** The whole stored history: charts of a part of it, a slider that moves it in time and another one for its length. */
@Composable
fun ClimateHistory(api: RpiApi, savedLen: Int, onLen: (Int) -> Unit) {
    var first by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    var lenH by remember { mutableIntStateOf(savedLen) }
    var end by remember { mutableStateOf<Long?>(null) }
    var part by remember { mutableStateOf<Part?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { now = System.currentTimeMillis() / 1000; delay(60_000) } }
    }
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { first?.let { climWindow(it, now, lenH, end) } to now }.conflate().collect { (w, t) ->
                try {
                    if (w == null) {
                        val r = api.climateRange(null, null, 10)
                        first = r["from"].long ?: r["to"].long ?: t
                    } else if (part?.let { it.covers(w) && t - it.at < 60 } != true) {
                        val r = api.climateRange(w.load.first, w.load.last + 1, 900)
                        part = Part(w.load.first, w.load.last, w.len, r["step"].long ?: 300, r["points"].arr.orEmpty().mapNotNull { climPoint(it) }, t)
                        r["from"].long?.let { first = it }
                    }
                    error = null
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { error = e.userMessage() }
            }
        }
    }
    val from = first
    if (from == null) {
        if (error != null) Note(error!!, NoteKind.ERR) else Text("Načítám historii…", style = MaterialTheme.typography.bodySmall)
        return
    }
    val w = climWindow(from, now, lenH, end)
    val lengths = climLengths(from, now)
    val shown = if (lenH in lengths) lenH else 0
    val p = part
    val step = p?.step ?: 300
    val empty = p == null || p.points.none { it.ts in w.t0..w.t1 }
    error?.let { Note(it, NoteKind.ERR) }
    ClimateCharts(p?.points.orEmpty(), w.t0, w.t1, null, step = step, note = when {
        empty -> if (p?.covers(w) == true) "Za tento úsek zatím nejsou data." else "Načítám historii…"
        step <= 300 -> "Měření každých 5 min."
        step < 7200 -> "Průměry po ${step / 60} min."
        else -> "Průměry po ${"%.1f".format(I18n.locale, step / 3600.0).removeSuffix(",0").removeSuffix(".0")} h."
    })
    val range = "${dayTime(w.t0)} – ${dayTime(w.t1)}"
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ end = w.end(w.t1 - w.len / 2) }, enabled = w.steps > 0 && w.t0 > w.from) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Dřív") }
            Text(range, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            IconButton({ end = w.end(w.t1 + w.len / 2) }, enabled = end != null) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Později") }
        }
        val steps = w.steps
        val move = tr("Posun v čase")
        Slider(if (end == null || steps == 0) steps.coerceAtLeast(1).toFloat() else ((w.t1 - w.from - w.len) / 300f).coerceIn(0f, steps.toFloat()),
            { v -> end = if (v >= steps - .5f) null else w.end(w.from + w.len + v.roundToLong() * 300) },
            Modifier.edgeDrag().semantics { contentDescription = move; stateDescription = range }, enabled = steps > 0, valueRange = 0f..steps.coerceAtLeast(1).toFloat())
        val length = climLength(shown)
        Row {
            Text("Délka úseku", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(length, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val lenName = tr("Délka úseku"); val lenText = tr(length)
        Slider(if (lengths.size > 1) lengths.indexOf(shown).toFloat() else 1f, { v ->
            val h = lengths[v.roundToInt().coerceIn(lengths.indices)]
            if (h != shown) {
                val mid = (w.t0 + w.t1) / 2                                 // the middle stays where it was
                lenH = h; onLen(h)
                if (end != null) end = climWindow(from, now, h, end).let { it.end(minOf(now, mid + it.len / 2)) }
            }
        }, Modifier.edgeDrag().semantics { contentDescription = lenName; stateDescription = lenText }, enabled = lengths.size > 1,
            valueRange = 0f..(lengths.size - 1).coerceAtLeast(1).toFloat(), steps = (lengths.size - 2).coerceAtLeast(0))
    }
}
