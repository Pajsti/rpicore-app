package cz.rpicore.wear.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.LevelIndicator
import androidx.wear.compose.material3.MaterialTheme
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.arr
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.objects
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.net.RequestClass
import cz.rpicore.wear.WatchGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/** Obal alba: vlastní/vložený z RPIcore, u Spotify URL z internetu. Malá cache v paměti. */
private object CoverCache {
    private val map = object : LinkedHashMap<String, ImageBitmap?>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, ImageBitmap?>) = size > 6
    }
    suspend fun load(g: WatchGraph, file: String?, url: String?): ImageBitmap? {
        val key = url ?: file ?: return null
        synchronized(map) { if (map.containsKey(key)) return map[key] }
        val bytes = try {
            if (url != null && url.startsWith("http")) withContext(Dispatchers.IO) {
                g.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body.bytes() else null }
            } else g.client.bytes("/api/media/cover?file=" + java.net.URLEncoder.encode(file, "UTF-8"))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: cz.rpicore.app.core.net.RpiError.NotFound) { null            // skladba obal nemá
        } catch (e: Exception) { return null }                                   // výpadek si nepamatovat, zkusí se příště
        val bmp = bytes?.let { b -> withContext(Dispatchers.Default) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 300) s *= 2
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
        } }
        synchronized(map) { map[key] = bmp }
        return bmp
    }
}

/** Smí tohle zařízení ovládat přehrávač? */
@Composable
private fun mayPlay(): Boolean {
    val s by LocalGraph.current.server.status.collectAsStateWithLifecycle()
    return s?.can("modules:media") != false
}

@Composable
fun MediaScreen(go: (String) -> Unit) {
    val g = LocalGraph.current
    PollStatus(3_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val m = s?.media
    val can = mayPlay()
    val actions = rememberActions()
    val scope = rememberCoroutineScope()
    var cover by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(m?.file, m?.cover) { cover = CoverCache.load(g, m?.file?.takeIf { !m.radio && !m.isExternal }, m?.cover) }

    // Hlasitost otočnou lunetou: lokálně hned, na server jen poslední hodnota po krátké pauze.
    var vol by remember { mutableStateOf<Int?>(null) }
    var sendJob by remember { mutableStateOf<Job?>(null) }
    var acc by remember { mutableFloatStateOf(0f) }
    val serverVol = m?.volume?.takeIf { it >= 0 }
    val shown = vol ?: serverVol
    val volLock = remember { Mutex() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun bump(step: Int) {
        val base = (vol ?: serverVol)?.takeIf { can } ?: return
        val nv = (base + step).coerceIn(0, 100)
        vol = nv
        sendJob?.cancel()
        sendJob = scope.launch {
            delay(350)
            // Rozeslaný požadavek se nesmí rušit dalším otočením lunety (dřív hlásil „…was cancelled“);
            // ruší se jen čekání. Mutex drží pořadí, aby starší hodnota nepřepsala novější.
            try {
                withContext(NonCancellable) { volLock.withLock { g.api.setVolume(nv) } }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                actions.fail(e.message ?: "Hlasitost se nenastavila")
            }
            delay(4_000); vol = null
        }
    }

    Box(Modifier.fillMaxSize().onRotaryScrollEvent { e ->
        acc += e.verticalScrollPixels
        val steps = (acc / 30f).toInt()
        if (steps != 0) { acc -= steps * 30f; bump(steps * 2) }
        true
    }.focusRequester(focus).focusable(), contentAlignment = Alignment.Center) {
        cover?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(0.35f)) }
        if (shown != null) LevelIndicator(value = { shown / 100f }, modifier = Modifier.align(Alignment.CenterStart))
        Column(Modifier.fillMaxWidth().padding(top = 34.dp, bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                s == null -> Spinner()
                m == null || m.offline -> Text(if (s?.running("media") == true) "Přehrávač nedostupný" else "Modul média neběží",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 30.dp))
                else -> {
                    Text(raw(m.title).ifBlank { if (m.active) "Bez názvu" else "Nic nehraje" }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 34.dp))
                    Text(listOfNotNull(raw(m.artist).ifBlank { null }, if (m.radio) "rádio" else null, if (m.isSpotify) "Spotify" else null, if (m.isBluetooth) "Bluetooth" else null).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 40.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            // Pevné stejně široké sloty → tlačítka jsou přesně na středu kulatého displeje.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Slot(52.dp) { IconButton(modifier = Modifier.size(44.dp), enabled = can, onClick = { actions.run("prev", onDone = { g.server.refreshSoon() }) { g.api.prevFor(m) } }) { Icon(Icons.Default.SkipPrevious, "Předchozí") } }
                Slot(64.dp) {
                    FilledIconButton(onClick = {
                        actions.run("pp", onDone = { delay(300); g.server.refreshSoon() }) { g.api.playPauseFor(m) }
                    }, modifier = Modifier.size(56.dp), enabled = can) {
                        Icon(if (m?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, if (m?.playing == true) "Pauza" else "Přehrát")
                    }
                }
                Slot(52.dp) { IconButton(modifier = Modifier.size(44.dp), enabled = can, onClick = { actions.run("next", onDone = { g.server.refreshSoon() }) { g.api.nextFor(m) } }) { Icon(Icons.Default.SkipNext, "Další") } }
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Slot(52.dp) { FilledTonalIconButton(onClick = { go("library") }, modifier = Modifier.size(44.dp)) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Knihovna") } }
                Slot(52.dp) { FilledTonalIconButton(modifier = Modifier.size(44.dp), enabled = can, onClick = { actions.run("stop", onDone = { g.server.refreshSoon() }) { g.api.stopFor(m) } }) { Icon(Icons.Default.Stop, "Zastavit") } }
                Slot(52.dp) { FilledTonalIconButton(onClick = { go("radio") }, modifier = Modifier.size(44.dp)) { Icon(Icons.Default.Radio, "Rádio") } }
            }
            if (shown != null) Text("Hlasitost $shown %", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun itemName(i: JsonObject): String {
    i["directory"].str?.let { return it.substringAfterLast('/') }
    val t = i["title"].str; val a = i["artist"].str
    if (!t.isNullOrBlank()) return if (!a.isNullOrBlank()) "$a – $t" else t
    return i["file"].str.orEmpty().substringAfterLast('/').substringBeforeLast('.')
}

@Composable
fun LibraryScreen() {
    val g = LocalGraph.current
    val can = mayPlay()
    val actions = rememberActions()
    var path by rememberSaveable { mutableStateOf("") }
    val lib = rememberLoad(path) { g.api.media("browse", path, timeoutMs = 20_000).objects().filter { it["directory"] != null || it["file"] != null } }
    ListScreen {
        item { Header(if (path.isEmpty()) "Knihovna" else raw(path.substringAfterLast('/'))) }
        if (path.isNotEmpty()) item { NavButton("Zpět", Icons.Default.ArrowUpward) { path = path.substringBeforeLast('/', "") } }
        if (path.isNotEmpty()) item {
            ActionButton("Přehrát složku", Icons.Default.PlayArrow, enabled = can, primary = true) { actions.run("dir", "Přehrávám") { g.api.media("play_file", path, cls = RequestClass.UNSAFE) } }
        }
        when {
            lib.data == null && lib.error != null -> item { ErrorBox(lib.error) { lib.reload() } }
            lib.data == null -> item { Spinner() }
            lib.data.isEmpty() -> item { Note("Prázdné") }
        }
        lib.data.orEmpty().take(300).forEach { i ->
            val dir = i["directory"].str
            item {
                if (dir != null) NavButton(raw(itemName(i)), Icons.Default.Folder) { path = dir }
                else {
                    val f = i["file"].str.orEmpty()
                    ActionButton(raw(itemName(i)), Icons.Default.MusicNote, enabled = can, secondary = (i["duration"].double ?: i["time"].double)?.takeIf { it > 0 }?.let { mmss(it) }) {
                        actions.run("lib", "Přehrávám") { g.api.media("play_track", f, cls = RequestClass.UNSAFE) }
                    }
                }
            }
        }
    }
}

@Composable
fun RadioScreen() {
    val g = LocalGraph.current
    val can = mayPlay()
    val actions = rememberActions()
    val cfg = rememberLoad("radio") { g.api.config("media").obj }
    ListScreen {
        item { Header("Rádio") }
        val st = cfg.data?.get("radio_stations").objects()
        when {
            cfg.data == null && cfg.error != null -> item { ErrorBox(cfg.error) { cfg.reload() } }
            cfg.data == null -> item { Spinner() }
            st.isEmpty() -> item { Note("Žádné stanice – přidej je v telefonu") }
        }
        st.forEach { r ->
            val name = r["name"].str.orEmpty()
            item { ActionButton(raw(name), Icons.Default.Radio, enabled = can) { actions.run("radio", "Hraje: ${raw(name)}") { g.api.media("play_radio", name, cls = RequestClass.UNSAFE) } } }
        }
    }
}

@Composable
private fun Slot(width: androidx.compose.ui.unit.Dp, content: @Composable () -> Unit) =
    Box(Modifier.width(width), contentAlignment = Alignment.Center) { content() }
