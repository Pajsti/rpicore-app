package cz.rpicore.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.rpicore.app.core.json.*
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.i18n.Text
import kotlinx.serialization.json.JsonElement
import kotlin.math.abs
import kotlin.math.hypot

/** Oblast detekce pohybu; body jsou 0..1 šířky a výšky obrazu. */
data class Zone(val ignore: Boolean, val points: List<Pt>) {
    data class Pt(val x: Float, val y: Float)
    fun toMap() = mapOf("mode" to if (ignore) "ignore" else "watch", "points" to points.map { listOf(it.x, it.y) })

    companion object {
        const val MAX = 20
        fun parse(e: JsonElement?): List<Zone> = e.arr.orEmpty().mapNotNull { z ->
            val pts = z["points"].arr.orEmpty().mapNotNull { p ->
                val a = p.arr ?: return@mapNotNull null
                Pt(a.getOrNull(0).str?.toFloatOrNull() ?: return@mapNotNull null, a.getOrNull(1).str?.toFloatOrNull() ?: return@mapNotNull null)
            }
            if (pts.size < 3) null else Zone(z["mode"].str == "ignore", pts)
        }

        /** Tah prstem → mnohoúhelník (Douglas–Peucker); null = příliš malý. */
        fun shape(p: List<Pt>): List<Pt>? {
            val area = p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; (a.x * b.y - b.x * a.y).toDouble() } / 2
            if (p.size < 3 || abs(area) < 0.001) return null
            var eps = 0.006f
            var o = simplify(p, eps)
            while (o.size > 60) { eps *= 1.5f; o = simplify(p, eps) }
            return o.takeIf { it.size >= 3 }
        }

        private fun simplify(q: List<Pt>, eps: Float): List<Pt> {
            if (q.size < 3) return q
            val a = q.first(); val b = q.last()
            val l = hypot(b.x - a.x, b.y - a.y)
            var m = 0f; var k = 0
            for (i in 1 until q.size - 1) {
                val d = if (l < 1e-6f) hypot(q[i].x - a.x, q[i].y - a.y)
                else abs((b.x - a.x) * (a.y - q[i].y) - (a.x - q[i].x) * (b.y - a.y)) / l
                if (d > m) { m = d; k = i }
            }
            return if (m > eps) simplify(q.subList(0, k + 1), eps).dropLast(1) + simplify(q.subList(k, q.size), eps) else listOf(a, b)
        }
    }
}

private val WatchColor = Color(0xFF22D3A5)
private val IgnoreColor = Color(0xFFF37272)

/** Řádek v kartě Detekce pohybu: kolik oblastí je nakreslených + editor. */
@Composable
fun ZonesRow(raw: JsonElement?, resolution: JsonElement?, actions: Actions) {
    val g = LocalGraph.current
    var zones by remember { mutableStateOf(Zone.parse(raw)) }
    var edit by remember { mutableStateOf(false) }
    val ignored = zones.count { it.ignore }
    val watched = zones.size - ignored
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Oblasti detekce", style = MaterialTheme.typography.bodyLarge)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Text(if (watched > 0) "Hlídané: $watched" else "Hlídá se celý obraz", style = MaterialTheme.typography.bodySmall, color = muted)
            if (ignored > 0) Text("Vynechané: $ignored", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        OutlinedButton(onClick = { edit = true }) { Text("Upravit") }
    }
    if (edit) {
        val w = resolution.arr?.getOrNull(0).int ?: 640
        val h = resolution.arr?.getOrNull(1).int ?: 480
        ZoneEditor(zones, w.toFloat() / h.coerceAtLeast(1), actions.isBusy("zones"), { edit = false }) { new ->
            actions.run("zones", "Oblasti uloženy", refresh = false, onDone = { zones = new; edit = false }) {
                g.api.setConfig("camera", mapOf("motion.zones" to new.map { it.toMap() }))
            }
        }
    }
}

@Composable
private fun ZoneEditor(initial: List<Zone>, aspect: Float, saving: Boolean, onClose: () -> Unit, onSave: (List<Zone>) -> Unit) {
    var zones by remember { mutableStateOf(initial) }
    var ignore by remember { mutableStateOf(false) }
    var stroke by remember { mutableStateOf<List<Zone.Pt>>(emptyList()) }
    var hint by remember { mutableStateOf<String?>(null) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Oblasti detekce", style = MaterialTheme.typography.titleLarge)
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(!ignore, { ignore = false }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}) { Text("Hlídat") }
                    SegmentedButton(ignore, { ignore = true }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}) { Text("Nehlídat") }
                }
                // na šířku se obraz musí vejít i s tlačítky
                Box(Modifier.weight(1f, fill = false).aspectRatio(aspect).clip(MaterialTheme.shapes.small)) {
                    ServerImage("/rpicore/snapshot", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, fallback = "Kamera teď nemá obraz, oblasti jdou kreslit i naslepo.")
                    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                        fun pt(o: Offset) = Zone.Pt((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                        detectDragGestures(
                            onDragStart = { stroke = listOf(pt(it)); hint = null },
                            onDragCancel = { stroke = emptyList() },
                            onDragEnd = {
                                val s = Zone.shape(stroke)
                                when {
                                    s == null -> hint = "Oblast je moc malá, obtáhni ji tahem"
                                    zones.size >= Zone.MAX -> hint = "Maximálně 20 oblastí"
                                    else -> zones = zones + Zone(ignore, s)
                                }
                                stroke = emptyList()
                            },
                        ) { change, _ ->
                            change.consume()
                            val p = pt(change.position); val l = stroke.lastOrNull()
                            if (l == null || hypot(p.x - l.x, p.y - l.y) > 0.006f) stroke = stroke + p
                        }
                    }) {
                        zones.sortedBy { it.ignore }.forEach { drawZone(it.points, it.ignore, true) }
                        if (stroke.size > 1) drawZone(stroke, ignore, false)
                    }
                }
                Text(hint ?: "Vyber typ a obtáhni místo v obraze jedním tahem. Bez hlídané oblasti se hlídá celý obraz kromě vynechaných míst.",
                    style = MaterialTheme.typography.bodySmall, color = if (hint != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (zones.isEmpty()) Empty("Žádné oblasti, hlídá se celý obraz.")
                    zones.forEachIndexed { i, z ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Dot(if (z.ignore) IgnoreColor else WatchColor, 12)
                            Text("Oblast ${i + 1}")
                            Text(if (z.ignore) "Nehlídat" else "Hlídat", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { zones = zones.mapIndexed { k, x -> if (k == i) x.copy(ignore = !x.ignore) else x } }) { Text("Přepnout") }
                            SmallIconButton(Icons.Default.Delete, "Smazat oblast", { zones = zones.filterIndexed { k, _ -> k != i } })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !saving, onClick = { onSave(zones) }) { Text("Uložit") }
                    OutlinedButton(onClick = onClose) { Text("Zrušit") }
                }
            }
        }
    }
}

private fun DrawScope.drawZone(p: List<Zone.Pt>, ignore: Boolean, closed: Boolean) {
    val path = Path().apply {
        p.forEachIndexed { i, q -> if (i == 0) moveTo(q.x * size.width, q.y * size.height) else lineTo(q.x * size.width, q.y * size.height) }
        if (closed) close()
    }
    val c = if (ignore) IgnoreColor else WatchColor
    if (closed) drawPath(path, c.copy(alpha = 0.3f))
    drawPath(path, c, style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round,
        pathEffect = if (ignore) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())) else null))
}
