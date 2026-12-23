package cz.rpicore.wear.ui

import kotlinx.coroutines.launch
import androidx.compose.runtime.DisposableEffect
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.long
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.objects
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.media.MkvMjpegReader
import cz.rpicore.app.core.model.CamFiles
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.wear.WatchGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/** Dekódování JPEG zmenšeného pro hodinky (stačí ~320 px, šetří paměť i CPU). */
internal fun decodeSmall(b: ByteArray, maxPx: Int = 360): ImageBitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(b, 0, b.size, o)
    var s = 1
    while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
    return BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
}

private suspend fun readJpegFrames(input: InputStream, onFrame: suspend (ByteArray) -> Unit) {
    val buf = java.io.ByteArrayOutputStream(64 * 1024)
    var inFrame = false
    var prev = -1
    val chunk = ByteArray(16 * 1024)
    while (coroutineContext.isActive) {
        val n = input.read(chunk)
        if (n < 0) throw java.io.EOFException("konec streamu")
        for (k in 0 until n) {
            val b = chunk[k].toInt() and 0xFF
            if (!inFrame) {
                if (prev == 0xFF && b == 0xD8) { inFrame = true; buf.reset(); buf.write(0xFF); buf.write(0xD8) }
            } else {
                buf.write(b)
                if (prev == 0xFF && b == 0xD9) { onFrame(buf.toByteArray()); inFrame = false }
                else if (buf.size() > 4 * 1024 * 1024) { inFrame = false; buf.reset() }
            }
            prev = b
        }
    }
}

/**
 * Živý obraz: přímo (Wi-Fi/LTE) MJPEG stream jako v telefonu; přes telefon (Bluetooth) nebo když stream
 * nejde, obnovované snímky `/rpicore/snapshot` (relé streamy neumí).
 */
@Composable
fun LivePreview(modifier: Modifier, contentScale: ContentScale = ContentScale.Crop, onState: (String) -> Unit = {}) {
    val g = LocalGraph.current
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val viaPhone = ep.active == EndpointId.PHONE
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viaPhone) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var streamFails = 0
            while (isActive) {
                if (!viaPhone && streamFails < 2) {
                    onState("živě")
                    try {
                        withContext(Dispatchers.IO) {
                            g.client.openStream("/rpicore/videostream/mjpeg?t=${System.currentTimeMillis()}", readTimeoutMs = 15_000).use { r ->
                                var last = 0L
                                readJpegFrames(r.body.byteStream()) { b ->
                                    // max ~6 snímků/s – hodinky víc nepotřebují
                                    val now = System.currentTimeMillis()
                                    if (now - last >= 160) { last = now; decodeSmall(b)?.let { img = it; err = null; streamFails = 0 } }
                                }
                            }
                        }
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { streamFails++ }
                    delay(1_000)
                } else {
                    onState(if (viaPhone) "snímky přes telefon" else "snímky")
                    try {
                        val b = g.client.bytes("/rpicore/snapshot")
                        img = withContext(Dispatchers.Default) { decodeSmall(b) }
                        err = null
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { err = "Náhled nedostupný" }
                    delay(if (viaPhone) 2_500 else 1_000)
                    if (!viaPhone && streamFails >= 2 && System.currentTimeMillis() % 30_000 < 1_100) streamFails = 0 // občas zkusit stream znovu
                }
            }
        }
    }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val i = img
        when {
            i != null -> Image(i, "Živý obraz", Modifier.fillMaxSize(), contentScale = contentScale)
            err != null -> Text(err!!, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
            else -> Spinner()
        }
    }
}

@Composable
fun CamFullScreen() {
    var mode by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LivePreview(Modifier.fillMaxSize(), ContentScale.Fit) { mode = it }
        Text(mode, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
    }
}

/** Vybraný záznam pro obrazovku klipu (navigace hodinek nese jen trasu). */
object CamSelection { var item: CamItem? = null; var snap: CamItem? = null }

private suspend fun loadItems(g: WatchGraph): List<CamItem> {
    fun list(o: kotlinx.serialization.json.JsonObject?) = o?.get("files").objects().map { f ->
        mapOf("name" to f["name"].str, "path" to f["path"].str, "size" to f["size"].long, "size_str" to f["size_str"].str, "mtime" to f["mtime"].double)
    }
    val recs = runCatching { g.api.files("recordings").obj }
    val snaps = g.api.files("snapshots").obj
    return CamFiles.parse(list(recs.getOrNull()) + list(snaps))
}

/** Historie pohybu: klipy a snímky při pohybu, nejnovější nahoře. Klip se dá přehrát, jinak aspoň snímek. */
@Composable
fun MotionScreen(go: (String) -> Unit) {
    val g = LocalGraph.current
    val data = rememberLoad("motion") { loadItems(g) }
    // Jen posledních 5, další po klepnutí (seznam byl dlouhý přes celé hodinky).
    var shown by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(5) }
    ListScreen {
        item { Header("Pohyb") }
        when {
            data.data == null && data.error != null -> { item { ErrorBox(data.error) { data.reload() } }; return@ListScreen }
            data.data == null -> { item { Spinner() }; return@ListScreen }
        }
        val all = data.data!!
        val snaps = all.filter { it.kind == CamItem.Kind.SNAPSHOT }
        val clips = all.filter { it.kind == CamItem.Kind.CLIP }
        // Pohyb = klip; snímky bez klipu (detekce bez nahrávání) jsou také pohyb.
        val events = (clips.map { it to CamFiles.snapshotFor(it, snaps) } +
            snaps.filter { s -> clips.none { s.startMs in (it.startMs - 2_000)..it.endMs } }.map { null to it })
            .sortedByDescending { (c, s) -> c?.startMs ?: s!!.startMs }
        if (events.isEmpty()) item { Note("Zatím žádný pohyb") }
        events.take(shown).forEach { (clip, snap) ->
            val t = (clip ?: snap!!).startMs
            item {
                ActionButton(fmtEpochMs(t), if (clip != null) Icons.Default.PlayArrow else Icons.Default.Videocam,
                    secondary = clip?.let { "klip · ${it.sizeStr}" } ?: "jen snímek") {
                    CamSelection.item = clip; CamSelection.snap = snap; go("clip")
                }
            }
        }
        if (events.size > shown) item {
            androidx.wear.compose.material3.CompactButton(onClick = { shown += 10 }, label = { Text("Zobrazit více (${events.size - shown})") })
        }
    }
}

fun fmtEpochMs(ms: Long): String = fmtWhen(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().toString())

/** Přehrání klipu pohybu (MJPEG v MKV, bez zvuku). Přes telefon jen snímek – klip má jednotky MB. */
@Composable
fun ClipScreen() {
    val g = LocalGraph.current
    val clip = CamSelection.item
    val snap = CamSelection.snap
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val direct = ep.active != EndpointId.PHONE
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var replay by remember { mutableIntStateOf(0) }
    // Klip zůstane v cache hodinu od odchodu, pak ho úklid smaže.
    DisposableEffect(clip?.path) {
        onDispose { clip?.let { c -> g.clips.touch(c.path, c.size); g.scope.launch(Dispatchers.IO) { g.clips.prune() } } }
    }
    LaunchedEffect(clip?.path, direct, replay) {
        frame = null
        // Nejdřív snímek (rychlý, funguje i přes telefon).
        snap?.let { s -> runCatching { g.client.bytes(g.api.downloadPath(s.path, true)) }.getOrNull()?.let { b -> frame = withContext(Dispatchers.Default) { decodeSmall(b) } } }
        if (clip == null) { status = if (frame == null) "Snímek nejde načíst" else null; return@LaunchedEffect }
        if (!direct) { status = "Klip jde přehrát jen přes Wi-Fi hodinek"; return@LaunchedEffect }
        if (clip.size > 25L * 1024 * 1024) { status = "Klip je moc velký (${clip.sizeStr})"; return@LaunchedEffect }
        if (!g.clips.has(clip.path, clip.size)) status = "Stahuji ${clip.sizeStr}…"
        val file = try { g.clips.load(clip.path, clip.size) { g.client.download(g.api.downloadPath(clip.path, true), it) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            status = "Klip nejde stáhnout"; return@LaunchedEffect
        }
        status = null
        // Časy snímků jako v telefonu: staré klipy mají video „zrychlené“ (fps při muxu ≠ skutečné) → přepočet na délku klipu.
        val frames = withContext(Dispatchers.Default) {
            val src = file.source().buffer()
            val r = MkvMjpegReader(src)
            val list = src.use { generateSequence { runCatching { r.next() }.getOrNull() }.toList() }
            val span = list.lastOrNull()?.timeMs ?: 0
            val dur = (r.durationMs ?: 0).let { if (it > 0) it else clip.durationMs }
            val avg = if (list.size > 1) span / (list.size - 1) else 0
            val scale = if (dur > 0 && span > 0 && span + avg < dur * 0.9) dur.toDouble() / (span + avg) else 1.0
            list.map { (it.timeMs * scale).toLong() to it.jpeg }
        }
        val n = frames.size
        val t0 = System.currentTimeMillis()
        for ((at, jpeg) in frames) {
            if (!isActive) break
            val wait = at - (System.currentTimeMillis() - t0)
            if (wait < -300) continue // zpoždění → snímek přeskočit
            if (wait > 0) delay(wait)
            withContext(Dispatchers.Default) { decodeSmall(jpeg) }?.let { frame = it }
        }
        status = if (n == 0) "Klip nejde přečíst" else "Konec · klepni pro opakování"
    }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable { if (status?.startsWith("Konec") == true) { status = null; replay++ } },
        contentAlignment = Alignment.Center) {
        frame?.let { Image(it, "Záznam pohybu", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp, start = 30.dp, end = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(fmtEpochMs((clip ?: snap)?.startMs ?: 0), style = MaterialTheme.typography.labelSmall, color = Color.White)
            status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center) }
        }
        if (frame == null && status == null) Spinner()
    }
}
