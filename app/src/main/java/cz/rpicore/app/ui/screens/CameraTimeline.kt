package cz.rpicore.app.ui.screens

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import cz.rpicore.app.ui.i18n.Icon
import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import cz.rpicore.app.*
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.media.ClipFile
import cz.rpicore.app.core.media.GrowingBytes
import cz.rpicore.app.core.model.CamFiles
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.userMessage
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.IconButton
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val HM = DateTimeFormatter.ofPattern("H:mm")
private val HMS = DateTimeFormatter.ofPattern("H:mm:ss")
private fun Long.local() = java.time.Instant.ofEpochMilli(this).atZone(cz.rpicore.app.core.model.PiTime.zone)
private fun dayLabel(d: LocalDate): String {
    val today = cz.rpicore.app.core.model.PiTime.today()
    return when (d) {
        today -> "Dnes"
        today.minusDays(1) -> "Včera"
        else -> d.format(cz.rpicore.app.core.i18n.I18n.dayFormat("EEE ", ""))
    }
}

/**
 * Kterým směrem se záznamy přehrávají samy: kdo si dvakrát po sobě pustí starší, tomu pojedou dál starší, po dvou
 * novějších zase novější. Co se pustilo samo, se nepočítá.
 */
internal data class PlayOrder(val back: Boolean = false, private val last: Boolean? = null) {
    fun step(back: Boolean) = PlayOrder(if (back == last) back else this.back, back)
}

/** Do jaké chvíle skočit (z oznámení „Pohyb zaznamenán“ → `camera@<ms>`). Spotřebuje se jednou. */
object CameraFocus { var atMs by mutableStateOf<Long?>(null) }

/**
 * Záznamy kamery jako časová osa po dnech: vyznačené úseky se záznamem/pohybem, klepnutí přehraje
 * záznam přímo v appce (bez ukládání do telefonu).
 */
@Composable
fun RecordingsCard(reloadKey: Int, actions: Actions, motion: MotionSetup) {
    val g = LocalGraph.current
    val recs = rememberLoad("recordings", reloadKey) { g.api.files("recordings").obj }
    val snaps = rememberLoad("snapshots", reloadKey) { g.api.files("snapshots").obj }
    val items = remember(recs.data, snaps.data, cz.rpicore.app.core.model.PiTime.zone) {
        fun list(o: kotlinx.serialization.json.JsonObject?) = o?.get("files").objects().map { f ->
            mapOf("name" to f["name"].str, "path" to f["path"].str, "size" to f["size"].long, "size_str" to f["size_str"].str, "mtime" to f["mtime"].double)
        }
        CamFiles.parse(list(recs.data) + list(snaps.data))
    }
    val days = remember(items) { items.groupBy { it.day() }.toSortedMap(compareByDescending { it }) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var selected by remember { mutableStateOf<CamItem?>(null) }
    var zoomReq by remember { mutableIntStateOf(0) }
    var order by remember { mutableStateOf(PlayOrder()) }
    fun choose(to: CamItem) {
        val from = selected
        selected = to
        if (from == null || from == to || !from.isVideo || !to.isVideo) return
        val o = order.step(back = to.startMs < from.startMs)
        if (o.back != order.back) actions.toast(if (o.back) "Teď se budou samy přehrávat starší záznamy" else "Teď se budou samy přehrávat novější záznamy")
        order = o
    }
    val confirm = rememberConfirm()
    // Přehrávač je nad seznamem; po výběru ze seznamu nebo z oznámení se na něj stránka posune.
    val playerView = remember { BringIntoViewRequester() }
    var showReq by remember { mutableIntStateOf(0) }
    LaunchedEffect(showReq) { if (showReq > 0) { delay(150); playerView.bringIntoView() } }

    // Výchozí den = nejnovější se záznamy; skok z oznámení na nejbližší záznam.
    LaunchedEffect(days, CameraFocus.atMs) {
        val focus = CameraFocus.atMs
        if (focus != null && items.isNotEmpty()) {
            val best = items.filter { it.isVideo }.minWithOrNull(compareBy({ it.distance(focus) }, { it.kind != CamItem.Kind.CLIP }))
                ?: items.minByOrNull { kotlin.math.abs(it.startMs - focus) }
            if (best != null) { day = best.day(); selected = best; order = PlayOrder(); zoomReq++; showReq++ }
            CameraFocus.atMs = null
        } else if (day == null || day !in days) day = days.keys.firstOrNull()
    }

    SectionCard("Záznamy", Icons.Default.History, subtitle = items.takeIf { it.isNotEmpty() }?.let {
        listOf(plural(it.count { i -> i.isVideo }, "záznam", "záznamy", "záznamů"), plural(it.count { i -> !i.isVideo }, "snímek", "snímky", "snímků"),
            plural(days.size, "den", "dny", "dní")).joinToString(" · ")
    }, actions = { SmallIconButton(Icons.Default.Refresh, "Obnovit", { recs.reload(); snaps.reload() }) }) {
        when {
            recs.data == null && recs.error != null -> { ErrorCard(recs.error!!) { recs.reload() }; return@SectionCard }
            recs.data == null -> { Loading(); return@SectionCard }
            items.isEmpty() -> { Empty("Zatím žádné záznamy. Klipy vznikají při pohybu v režimu Pryč."); return@SectionCard }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(days.keys.toList()) { d ->
                val n = days[d].orEmpty().count { it.isVideo }
                FilterChip(d == day, { day = d; selected = null }, { Text(dayLabel(d) + if (n > 0) " · $n" else "") })
            }
        }
        val dayItems = days[day].orEmpty()
        var playhead by remember { mutableStateOf<Long?>(null) }
        DayTimeline(day ?: cz.rpicore.app.core.model.PiTime.today(), dayItems, selected, { playhead }, zoomReq) { choose(it) }

        // Až bude vybraný záznam stažený celý, připravit 2 na každou stranu (nejdřív tam, kam se prochází) → plynulé přepínání.
        // Na mobilních datech podle nastavení pod obrazem kamery.
        val net by g.endpoints.state.collectAsStateWithLifecycle()
        val st by g.settings.flow.collectAsStateWithLifecycle()
        val low = net.net.mobile && st.mobileSaver
        val preload = if (net.net.mobile) st.mobilePreload else net.net.hasLan
        val vids = remember(dayItems) { dayItems.filter { it.isVideo } }
        LaunchedEffect(selected, vids, low, preload, order.back) {
            val i = vids.indexOf(selected)
            val d = if (order.back) -1 else 1
            g.clipQueue.then(if (!preload || i < 0) emptyList() else listOf(i + d, i + 2 * d, i - d, i - 2 * d)
                .mapNotNull { vids.getOrNull(it) }.filter { it.size in 1..MAX_PRELOAD }.map { ClipKey(it, low) })
        }

        selected?.let { sel -> Column(Modifier.bringIntoViewRequester(playerView)) {
            val prev = dayItems.lastOrNull { it.startMs < sel.startMs && (it.isVideo || vids.isEmpty()) }
            val next = dayItems.firstOrNull { it.startMs > sel.startMs && (it.isVideo || vids.isEmpty()) }
            // [auto] = barva pro směr, kterým se přehrává dál samo
            val step: @Composable (Boolean, Color) -> Unit = { back, auto ->
                val to = if (back) prev else next
                IconButton(onClick = { to?.let { choose(it) } }, enabled = to != null) {
                    Icon(if (back) Icons.Default.SkipPrevious else Icons.Default.SkipNext, if (back) "Předchozí" else "Další",
                        tint = if (sel.isVideo && order.back == back && to != null) auto else LocalContentColor.current)
                }
            }
            if (sel.isVideo) RecordingPlayer(sel, low, motion, step, onPosition = { playhead = it }, onEnded = {
                // automaticky sousední záznam téhož dne, tím směrem, kterým se prochází
                (if (order.back) vids.lastOrNull { it.startMs < sel.startMs } else vids.firstOrNull { it.startMs > sel.startMs })?.let { selected = it }
            }) else SnapshotView(sel, step)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val auto = MaterialTheme.colorScheme.primary
                step(true, auto)
                Column(Modifier.weight(1f)) {
                    Text("${sel.kind.label} · ${sel.atMs.local().format(HMS)}", style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(sel.takeIf { it.isVideo }?.let { "${it.durationMs / 1000} s" }, dec(sel.sizeStr).ifBlank { null }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (may(Perm.FILES)) IconButton(onClick = { confirm.ask("Smazat ${raw(sel.name)}?") {
                    actions.run("del:${sel.path}", "Smazáno", refresh = false, onDone = { selected = null; recs.reload(); snaps.reload() }) {
                        g.api.deleteFile(sel.path)
                        if (sel.isVideo) CamFiles.snapshotFor(sel, dayItems.filter { !it.isVideo })?.let { g.api.deleteFile(it.path) }
                    } } }) { Icon(Icons.Default.Delete, "Smazat") }
                step(false, auto)
            }
            ExportRow(sel, low, actions)
        } }

        // Seznam jen pro vybraný den: posledních 5, další po klepnutí na „Zobrazit více“.
        val rows = remember(dayItems) {
            val lone = dayItems.filter { s -> !s.isVideo && vids.none { v -> CamFiles.snapshotFor(v, listOf(s)) != null } }
            (vids + lone).sortedByDescending { it.atMs }
        }
        var shown by remember(day) { mutableIntStateOf(5) }
        // vybraný záznam (z osy / oznámení) musí být v seznamu vidět
        val selIdx = rows.indexOf(selected)
        val limit = maxOf(shown, selIdx + 1)
        rows.take(limit).forEach { it0 ->
            val thumb = if (it0.isVideo) CamFiles.snapshotFor(it0, dayItems.filter { s -> !s.isVideo }) else it0
            ListRow("${it0.atMs.local().format(HM)} · ${it0.kind.label}",
                if (it0.isVideo) "${it0.durationMs / 1000} s · ${dec(it0.sizeStr)}" else dec(it0.sizeStr),
                if (it0.isVideo) Icons.Default.PlayCircle else Icons.Default.Image, onClick = { choose(it0); showReq++ },
                leading = thumb?.let { t -> { ServerImage(g.api.downloadPath(t.path, true), Modifier.size(64.dp, 48.dp).clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop) } }) {
                if (it0 == selected) Icon(Icons.Default.GraphicEq, "Přehrává se", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (rows.size > limit) OutlinedButton(onClick = { shown = limit + 20 }, modifier = Modifier.fillMaxWidth()) {
            Text("Zobrazit více (${rows.size - limit})")
        }
    }
    confirm.Dialog()
}

/** Uložit vybraný záznam do galerie, nebo ho poslat do jiné aplikace. Video se kvůli tomu převádí na MP4. */
@Composable
private fun ExportRow(item: CamItem, low: Boolean, actions: Actions) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val app = rememberAppScope()
    val screen = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var ask by remember { mutableStateOf<Pair<CamItem, Boolean>?>(null) }       // přehrávač mezitím může přejít na další záznam
    fun start(item: CamItem, quality: Quality, scope: CoroutineScope, use: suspend (Exports.Ready) -> Unit) = scope.launch {
        try {
            g.exports.with(item, quality, low) { r -> use(r); if (r.silent) actions.toast("Zvuk se nepodařilo převést, video je bez něj") }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { actions.toast(e.userMessage()) }
    }
    // Uložení doběhne i po odchodu z obrazovky, okno Sdílet by tam ale už překvapilo.
    fun go(item: CamItem, share: Boolean, quality: Quality) =
        if (share) start(item, quality, screen) { r -> lifecycle.withResumed { g.exports.share(ctx, r) } }
        else start(item, quality, app) { r -> g.exports.toGallery(r); actions.toast("Uloženo do galerie") }
    /** Snímek je malý, u něj není z čeho vybírat. */
    fun press(share: Boolean) { if (item.isVideo) ask = item to share else go(item, share, Quality.ORIGINAL) }
    ask?.let { (clip, share) ->
        val whole = low && !g.clips.has(clip.path, clip.size)
        AlertDialog(onDismissRequest = { ask = null }, title = { Text(if (share) "V jaké kvalitě sdílet?" else "V jaké kvalitě stáhnout?") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Záznam z ${clip.atMs.local().format(HMS)}", style = MaterialTheme.typography.bodySmall)
                Quality.entries.forEach { q ->
                    ListRow(q.label, q.hint, onClick = { ask = null; go(clip, share, q) })
                    if (whole && q == Quality.ORIGINAL) Text("Přes mobilní data se stáhne ${dec(clip.sizeStr)}.", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall,
                        color = LocalSemantic.current.warn)
                }
            }
        }, confirmButton = { TextButton(onClick = { ask = null }) { Text("Zrušit") } })
    }
    val now = g.exports.now
    if (now != null) Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val p = now.progress
            val at = now.item.atMs.local().format(HMS)
            Text(if (!now.item.isVideo) "Stahuji snímek z $at…" else if (p == null) "Stahuji záznam z $at…" else "Připravuji video z $at… ${(p * 100).toInt()} %",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = now::cancel) { Text("Zrušit") }
        }
        now.progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { press(share = false) }, Modifier.weight(1f)) { Icon(Icons.Default.Download, null); Gap(); Text("Stáhnout") }
        OutlinedButton(onClick = { press(share = true) }, Modifier.weight(1f)) {
            Icon(Icons.Default.Share, null); Gap(); Text("Sdílet") }
    }
}

private const val MIN_VIEW_MS = 2 * 60_000L

/**
 * Osa dne: úseky záznamů (barevně), snímky (tečky), přehrávací pozice; klepnutí vybere nejbližší záznam.
 * Přibližuje se roztažením dvěma prsty (až na pár minut) nebo tlačítky, posouvá se tažením do stran.
 */
@Composable
private fun DayTimeline(day: LocalDate, items: List<CamItem>, selected: CamItem?, playhead: () -> Long?, zoomReq: Int, onPick: (CamItem) -> Unit) {
    val zone = cz.rpicore.app.core.model.PiTime.zone
    val dayStart = remember(day, zone) { day.atStartOfDay(zone).toInstant().toEpochMilli() }
    val dayMs = remember(day, zone) { dayLength(day, zone) }
    val primary = MaterialTheme.colorScheme.primary
    val sel = MaterialTheme.colorScheme.tertiary
    val warn = LocalSemantic.current.warn
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val tick = MaterialTheme.colorScheme.outlineVariant
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val nowLine = MaterialTheme.colorScheme.error
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = label)
    val measurer = rememberTextMeasurer()
    var viewLen by remember(dayStart) { mutableLongStateOf(dayMs) }
    var viewStart by remember(dayStart) { mutableLongStateOf(dayStart) }
    fun setView(start: Long, len: Long) {
        val l = len.coerceIn(MIN_VIEW_MS, dayMs)
        viewLen = l; viewStart = start.coerceIn(dayStart, dayStart + dayMs - l)
    }
    /** Tlačítka: přiblížit/oddálit s [t] uprostřed výřezu. */
    fun zoomCentered(t: Long, factor: Float) {
        val l = (viewLen / factor).toLong().coerceIn(MIN_VIEW_MS, dayMs)
        setView(t - l / 2, l)
    }
    fun center() = selected?.let { (it.startMs + it.endMs) / 2 } ?: playhead() ?: (viewStart + viewLen / 2)

    // Skok z oznámení → hodina kolem záznamu.
    LaunchedEffect(zoomReq) { if (zoomReq > 0) selected?.let { setView(it.startMs - 30 * 60_000L, 60 * 60_000L) } }
    // Vybraný záznam / přehrávání mimo výřez → posunout.
    LaunchedEffect(selected) {
        val s0 = selected ?: return@LaunchedEffect
        if (viewLen < dayMs && (s0.startMs < viewStart || s0.startMs > viewStart + viewLen)) setView(s0.startMs - viewLen / 3, viewLen)
    }
    // Přehrávání právě přejelo pravý okraj → posunout dál (ručně odsunutý výřez nechat být).
    LaunchedEffect(dayStart) {
        snapshotFlow(playhead).collect { p ->
            val end = viewStart + viewLen
            if (p != null && viewLen < dayMs && p > end && p - end < maxOf(viewLen / 20, 3_000L)) setView(p - viewLen / 5, viewLen)
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (viewLen >= dayMs) "Celý den · přibliž roztažením prstů"
            else "${viewStart.local().format(HM)} – ${(viewStart + viewLen).local().format(HM)} · ${fmtSpan(viewLen)}",
            style = MaterialTheme.typography.labelSmall, color = label, modifier = Modifier.weight(1f))
        IconButton(onClick = { zoomCentered(center(), 1 / 4f) }, enabled = viewLen < dayMs) { Icon(Icons.Default.ZoomOut, "Oddálit") }
        IconButton(onClick = { zoomCentered(center(), 4f) }, enabled = viewLen > MIN_VIEW_MS) { Icon(Icons.Default.ZoomIn, "Přiblížit") }
        IconButton(onClick = { setView(dayStart, dayMs) }, enabled = viewLen < dayMs) { Icon(Icons.Default.ZoomOutMap, "Celý den") }
    }
    Canvas(Modifier.fillMaxWidth().height(80.dp)
        .pointerInput(dayStart) {
            // Dva prsty = zoom kolem středu prstů; jeden prst vodorovně = posun (jen přiblížená osa, svislý tah nechá rolovat stránku).
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var mode = 0
                var acc = Offset.Zero
                do {
                    val ev = awaitPointerEvent()
                    if (ev.changes.count { it.pressed } >= 2) mode = 2
                    if (mode == 0) {
                        acc += ev.calculatePan()
                        if (acc.getDistance() > viewConfiguration.touchSlop)
                            mode = if (kotlin.math.abs(acc.x) > kotlin.math.abs(acc.y) && viewLen < dayMs) 1 else -1
                    }
                    if (mode > 0) {
                        val w = size.width.toFloat()
                        val c = ev.calculateCentroid().takeIf { it != Offset.Unspecified }?.x ?: (w / 2)
                        val z = if (mode == 2) ev.calculateZoom() else 1f
                        val pan = ev.calculatePan().x
                        val tAt = viewStart + (c / w * viewLen).toLong()
                        val l = (viewLen / z).toLong().coerceIn(MIN_VIEW_MS, dayMs)
                        setView(tAt - (c / w * l).toLong() - (pan / w * l).toLong(), l)
                        ev.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (ev.changes.any { it.pressed })
            }
        }
        .pointerInput(items, dayStart) {
            detectTapGestures { o ->
                val t = viewStart + (o.x / size.width * viewLen).toLong()
                val tol = maxOf(viewLen / 70, 15_000L)
                val hit = items.filter { it.isVideo && t in (it.startMs - tol)..(it.endMs + tol) }
                    .minByOrNull { it.distance(t) }
                    ?: items.filter { kotlin.math.abs(it.startMs - t) < tol }.minByOrNull { kotlin.math.abs(it.startMs - t) }
                hit?.let(onPick)
            }
        }) {
        val vEnd = viewStart + viewLen
        fun x(ms: Long) = ((ms - viewStart).toFloat() / viewLen * size.width).coerceIn(0f, size.width)
        val barTop = 8.dp.toPx(); val barH = 26.dp.toPx()
        drawRoundRect(track, Offset(0f, barTop), Size(size.width, barH), CornerRadius(6.dp.toPx()))
        // značky času: krok podle přiblížení (popisky aspoň ~44 dp od sebe)
        val minGap = 44.dp.toPx()
        val stepMin = listOf(1, 2, 5, 10, 15, 30, 60, 120, 180, 360).firstOrNull { it * 60_000f / viewLen * size.width >= minGap } ?: 360
        dayTicks(day, zone, stepMin, viewStart, vEnd).forEach { t ->
            val tx = x(t)
            drawLine(tick, Offset(tx, barTop + barH), Offset(tx, barTop + barH + 5.dp.toPx()), 1.dp.toPx())
            val txt = t.local().let { if (stepMin >= 60) "${it.hour}" else it.format(HM) }
            val lay = measurer.measure(txt, labelStyle)
            if (tx + 2.dp.toPx() + lay.size.width <= size.width) drawText(lay, topLeft = Offset(tx + 2.dp.toPx(), barTop + barH + 20.dp.toPx()))
        }
        val minW = 3.dp.toPx()
        items.filter { it.isVideo && it.endMs >= viewStart && it.startMs <= vEnd }.forEach { r ->
            val x0 = x(r.startMs); val x1 = maxOf(x(r.endMs), x0 + minW)
            drawRoundRect(if (r == selected) sel else primary, Offset(x0, barTop), Size(x1 - x0, barH), CornerRadius(2.dp.toPx()))
        }
        items.filter { !it.isVideo && it.startMs in viewStart..vEnd }.forEach { s0 ->
            drawCircle(if (s0 == selected) sel else warn, 2.5.dp.toPx(), Offset(x(s0.startMs), barTop + barH + 10.dp.toPx()))
        }
        val now = System.currentTimeMillis()
        if (now in viewStart..vEnd) drawLine(nowLine, Offset(x(now), barTop - 4.dp.toPx()), Offset(x(now), barTop + barH + 4.dp.toPx()), 2.dp.toPx())
        playhead()?.let { p -> if (p in viewStart..vEnd) drawLine(Color.White, Offset(x(p), barTop - 4.dp.toPx()), Offset(x(p), barTop + barH + 4.dp.toPx()), 2.dp.toPx()) }
    }
}

/** Délka dne v ms – v den změny času 23 nebo 25 hodin. */
internal fun dayLength(day: LocalDate, zone: java.time.ZoneId): Long =
    java.time.Duration.between(day.atStartOfDay(zone), day.plusDays(1).atStartOfDay(zone)).toMillis()

/** Značky na ose dne po [stepMin] minutách mezi [from] a [to]; po hodinách vždy v celou hodinu na hodinách. */
internal fun dayTicks(day: LocalDate, zone: java.time.ZoneId, stepMin: Int, from: Long, to: Long): List<Long> {
    val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val all = if (stepMin >= 60) (0 until 24 step stepMin / 60).asSequence().map { day.atTime(it, 0).atZone(zone).toInstant().toEpochMilli() } +
            (start + dayLength(day, zone))
        else generateSequence(start + (from - start) / (stepMin * 60_000L) * (stepMin * 60_000L)) { it + stepMin * 60_000L }.takeWhile { it <= to }
    return all.filter { it in from..to }.distinct().toList()
}

private fun fmtSpan(ms: Long): String = when {
    ms >= 3_600_000L -> "%.1f h".format(cz.rpicore.app.core.i18n.I18n.locale, ms / 3_600_000.0).replace(Regex("[.,]0 h"), " h")
    else -> "${ms / 60_000} min"
}

/** Přehrávání jednoho záznamu: čas a zvuk dává ExoPlayer, obraz [ClipFile]. */
@Stable
private class Playback(private val item: CamItem, val clip: ClipFile, private val player: ExoPlayer) {
    private var want by mutableStateOf(true)                        // má to hrát…
    private var enough by mutableStateOf(false)                     // …a je z čeho
    var atEnd by mutableStateOf(false)
    var pos by mutableLongStateOf(0L); private set
    var dur by mutableLongStateOf(item.durationMs); private set
    var img by mutableStateOf<ImageBitmap?>(null); private set
    /** Číslo snímku, který je vidět. */
    var frame by mutableIntStateOf(0); private set
    val playing get() = want && !atEnd
    val waiting get() = img == null || playing && !enough

    fun toggle() { if (atEnd) { player.seekTo(0); want = true } else want = !want }
    fun seek(ms: Long) = player.seekTo(ms)

    /** Vykresluje podle hodin ExoPlayeru. */
    suspend fun run(onPosition: (Long) -> Unit): Nothing {
        var shown = -1
        while (true) {
            pos = player.currentPosition
            dur = if (clip.complete && player.duration > 0) player.duration else maxOf(clip.durationMs, item.durationMs)
            enough = clip.complete || ClipFile.enough(pos, clip.loadedMs, dur, clip.loadingMs, enough)
            player.playWhenReady = want && enough
            onPosition(item.startMs + pos)
            val idx = clip.indexAt(pos)
            if (idx != shown) {
                shown = idx
                withContext(Dispatchers.IO) { clip.jpeg(idx)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }?.let { img = it; frame = idx }
            }
            delay(20)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun rememberPlayback(item: CamItem, clip: ClipFile, sound: ClipFile.Sound, onPosition: (Long?) -> Unit, onEnded: () -> Unit): Playback {
    val ctx = LocalContext.current
    val ended by rememberUpdatedState(onEnded)
    val player = remember {
        ExoPlayer.Builder(ctx).setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 300, 500).build()).build().apply {
            // Celé MKV ExoPlayer přetáčet neumí (vždy skočí na začátek), samotné MP3 nebo ticho ano.
            setMediaSource(when (sound) {
                ClipFile.Sound.OTHER -> ProgressiveMediaSource.Factory(FileDataSource.Factory()).createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(clip.file)))
                ClipFile.Sound.MP3 -> ProgressiveMediaSource.Factory({ ClipSound(clip.sound) }, DefaultExtractorsFactory().setConstantBitrateSeekingAlwaysEnabled(true))
                    .createMediaSource(MediaItem.fromUri("rpicore://${item.name}"))
                ClipFile.Sound.NONE -> SilenceMediaSource.Factory().setDurationUs(clip.durationMs.let { if (it > 0) it else item.durationMs }.coerceAtLeast(1) * 1000).createMediaSource()
            })
            prepare()
        }
    }
    val play = remember { Playback(item, clip, player) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { play.atEnd = state == Player.STATE_ENDED; if (play.atEnd && clip.error == null) ended() }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release(); onPosition(null) }
    }
    LaunchedEffect(player) { play.run(onPosition) }
    return play
}

/** Místo pro záznam na stránce. */
@Composable
private fun frame() = Modifier.fillMaxWidth().aspectRatio(4 / 3f).clip(MaterialTheme.shapes.medium)

/** Směr, kterým se přehrává dál samo, na černém pozadí. */
private val AutoOnBlack = Color(0xFF9CCBFF)

/**
 * Přehrání záznamu rovnou v appce: kamera ukládá MJPEG v MKV, který Android neumí dekódovat → snímky
 * najde [ClipFile] a dekóduje BitmapFactory, zvuk (MP3 stopa) a hodiny dává ExoPlayer.
 * Záznam leží jen v dočasných souborech aplikace a brzy se sám smaže ([ClipCleanup]).
 * [step] = tlačítko na starší (true) nebo novější záznam, barva označuje směr, kterým se přehrává dál samo.
 */
@Composable
private fun RecordingPlayer(item: CamItem, low: Boolean, motion: MotionSetup, step: @Composable (Boolean, Color) -> Unit, onPosition: (Long?) -> Unit, onEnded: () -> Unit) {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    var allowBig by remember(item.path) { mutableStateOf(item.size in 1..MAX_INLINE) }
    var attempt by remember(item.path) { mutableIntStateOf(0) }
    // Přehrává se, už když se záznam teprve stahuje.
    val file = remember(item.path, allowBig, attempt) { if (allowBig) g.clipQueue.open(ClipKey(item, low)) else null }
    val clip = remember(file) { file?.let { ClipFile(it) } }
    var sound by remember(clip) { mutableStateOf<ClipFile.Sound?>(null) }
    var failed by remember(clip) { mutableStateOf<String?>(null) }
    LaunchedEffect(clip) {
        if (clip == null) return@LaunchedEffect
        val all = launch(Dispatchers.IO) { clip.load { isActive } }
        sound = clip.begin()
        all.join()
        if (clip.error != null || clip.size == 0) failed = when (val e = clip.error) {
            null -> "soubor nejde přečíst"
            is RpiError.Timeout -> "Spojení se přerušilo"
            else -> e.userMessage()
        }
    }
    DisposableEffect(clip) { onDispose { clip?.close(); file?.let { g.clipQueue.close(it) }; g.leaveClip(item) } }
    val play = if (clip != null && sound != null) key(clip) { rememberPlayback(item, clip, sound!!, onPosition, onEnded) } else null

    // Volitelná vrstva „kde se hýbe obraz“ (oblasti a citlivost podle současného nastavení detekce).
    val prefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    var showMotion by remember { mutableStateOf(prefs.getBoolean("clip_motion", false)) }
    fun switchMotion() { showMotion = !showMotion; prefs.edit().putBoolean("clip_motion", showMotion).apply() }
    val moves = remember(clip) { clip?.let { Motions(it) } }
    LaunchedEffect(play, showMotion, motion) {
        if (play == null || moves == null) return@LaunchedEffect
        moves.clear()
        if (!showMotion) return@LaunchedEffect
        withTimeoutOrNull(1_500) { snapshotFlow { play.pos > 0 || !play.playing }.first { it } }     // nejdřív ať se rozjede obraz
        moves.search(motion) { play.frame }
    }
    val layer = moves.takeIf { showMotion }

    var full by remember { mutableStateOf(false) }
    val view: @Composable (Zoom, Modifier, Boolean, () -> Unit) -> Unit = { zoom, m, big, onTap ->
        ZoomBox(zoom, m, if (big) "Ovládání" else "Přehrát nebo pozastavit", onTap, over = {
            if (play != null) {
                if (play.waiting) CircularProgressIndicator()
                val sec by remember(play) { derivedStateOf { (item.startMs + play.pos) / 1000 } }
                Text((sec * 1000).local().format(HMS), Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(OnPicture, MaterialTheme.shapes.small).padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                if (!play.playing && !big) Icon(Icons.Default.PlayArrow, null, Modifier.size(64.dp), tint = Color.White.copy(alpha = .85f))
            } else if (clip != null && failed == null) CircularProgressIndicator()
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CamMessage(failed?.let { "Záznam nejde načíst: $it" } ?: "Velký záznam (${dec(item.sizeStr)})", onBlack = true)
                if (clip == null) Button(onClick = { allowBig = true }) { Text("Načíst a přehrát") } else Button(onClick = { attempt++ }) { Text("Zkusit znovu") }
            }
        }) {
            play?.img?.let {
                val aspect = it.width.toFloat() / it.height
                zoom.aspect = aspect
                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                layer?.at(play.frame)?.let { m -> Canvas(Modifier.fillMaxSize()) { drawMotion(m, aspect) } }
            }
        }
    }
    view(remember(item.path) { Zoom() }, frame(), false) { play?.toggle() }
    ClipControls(item, play, layer) { IconButton(onClick = { full = true }) { Icon(Icons.Default.Fullscreen, "Celá obrazovka") } }
    if (full) FullScreen({ full = false }, hold = if (play != null) !play.playing else clip == null || failed != null, controls = {
        ClipControls(item, play, layer, Modifier.align(Alignment.BottomCenter).padding(8.dp).background(OnPicture, MaterialTheme.shapes.medium),
            before = { step(true, AutoOnBlack) }) {
            step(false, AutoOnBlack)
            IconButton(onClick = ::switchMotion) { Icon(Icons.Default.CenterFocusStrong, "Ukázat pohyb", tint = if (showMotion) MotionColor else LocalContentColor.current) }
        }
    }) { onTap -> view(remember { Zoom() }, Modifier.fillMaxSize(), true, onTap) }

    if (play != null) failed?.let {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Záznam se nenačetl celý: $it", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { attempt++ }) { Text("Zkusit znovu") }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FilterChip(showMotion, ::switchMotion, { Text("Ukázat pohyb") }, leadingIcon = { Icon(Icons.Default.CenterFocusStrong, null, Modifier.size(18.dp)) })
        if (play != null && layer != null) MotionNote(play, layer)
    }
}

@Composable
private fun MotionNote(play: Playback, moves: Motions) = Text(when {
    moves.at(play.frame) != null -> "Pohyb v obraze"
    moves.searched < 1f -> "Hledám pohyb… ${(moves.searched * 100).toInt()} %"
    moves.none -> "Podle současného nastavení detekce tu žádný pohyb není"
    else -> "Teď se nic nehýbe"
}, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Přehrát/pozastavit, posuvník s místy, kde se něco hýbe, a čas. */
@Composable
private fun ClipControls(item: CamItem, play: Playback?, moves: Motions?, modifier: Modifier = Modifier, before: @Composable RowScope.() -> Unit = {}, after: @Composable RowScope.() -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        before()
        val playing = play?.playing == true
        IconButton(onClick = { play?.toggle() }, enabled = play != null) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pauza" else "Přehrát")
        }
        val pos = play?.pos ?: 0L
        val dur = (play?.dur ?: item.durationMs).coerceAtLeast(1)
        Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
            Slider(pos.toFloat().coerceIn(0f, dur.toFloat()), { play?.seek(it.toLong()) }, Modifier.fillMaxWidth(), enabled = play != null, valueRange = 0f..dur.toFloat())
            // kdy se v záznamu něco hýbe
            if (play != null && moves != null) Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                val w = 3.dp.toPx()
                moves.frames.forEach { i ->
                    val x = play.clip.time(i).toFloat() / dur * size.width
                    drawRect(MotionColor, Offset((x - w / 2).coerceIn(0f, size.width - w), 0f), Size(w, size.height))
                }
            }
        }
        Text("${mmss(pos / 1000.0)} / ${mmss(dur / 1000.0)}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
        after()
    }
}

/** Snímek z kamery; klepnutím se ukáže přes celý displej. */
@Composable
private fun SnapshotView(item: CamItem, step: @Composable (Boolean, Color) -> Unit) {
    val p = rememberServerPicture(LocalGraph.current.api.downloadPath(item.path, true))
    var full by remember { mutableStateOf(false) }
    val view: @Composable (Zoom, Modifier, String, () -> Unit) -> Unit = { zoom, m, label, onTap ->
        ZoomBox(zoom, m, label, onTap) {
            val i = p.img
            zoom.aspect = i?.run { width.toFloat() / height }
            if (i != null) Image(i, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else if (p.failed) CamMessage("Obraz není k dispozici", onBlack = true) else CircularProgressIndicator()
        }
    }
    view(remember(item.path) { Zoom() }, frame(), "Celá obrazovka") { full = true }
    if (full) FullScreen({ full = false }, controls = {
        Row(Modifier.align(Alignment.BottomCenter).padding(8.dp).background(OnPicture, MaterialTheme.shapes.medium)) { step(true, AutoOnBlack); step(false, AutoOnBlack) }
    }) { onTap -> view(remember { Zoom() }, Modifier.fillMaxSize(), "Ovládání", onTap) }
}

/** Zvuk záznamu pro ExoPlayer; na to, co se ještě nestáhlo, čeká. */
@OptIn(UnstableApi::class)
private class ClipSound(private val sound: GrowingBytes) : BaseDataSource(false) {
    private var from: DataSpec? = null
    private var at = 0
    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        if (sound.complete && spec.position > sound.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        from = spec; at = spec.position.toInt()
        transferStarted(spec)
        return if (sound.complete) (sound.size - at).toLong() else C.LENGTH_UNSET.toLong()
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val n = try { sound.read(at, buffer, offset, length) } catch (e: InterruptedException) { throw java.io.InterruptedIOException() }
        if (n < 0) return C.RESULT_END_OF_INPUT
        at += n; bytesTransferred(n)
        return n
    }
    override fun getUri() = from?.uri
    override fun close() { if (from != null) { from = null; transferEnded() } }
}

private const val MAX_INLINE = 60L * 1024 * 1024
/** Přednačítají se jen menší klipy (velikost v původní kvalitě). */
private const val MAX_PRELOAD = 30L * 1024 * 1024
