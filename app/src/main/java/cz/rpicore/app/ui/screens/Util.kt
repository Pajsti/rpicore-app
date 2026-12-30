package cz.rpicore.app.ui.screens

import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VideocamOff
import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.material3.MaterialTheme
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import cz.rpicore.app.AppGraph
import cz.rpicore.app.ui.LocalGraph
import cz.rpicore.app.ui.components.Zoom
import cz.rpicore.app.ui.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

// ---------- formátování (jako fmt/dur/fmtWhen/mmss ve WebUI)

fun fmt(v: Double?, d: Int, unit: String) = v?.let { String.format(cz.rpicore.app.core.i18n.I18n.locale, "%.${d}f", it) + unit } ?: "—"

/** "1 cyklus", "2 cykly", "5 cyklů". */
fun plural(n: Int, one: String, few: String, many: String) = "$n " + when (n) { 1 -> one; in 2..4 -> few; else -> many }

/** "3.7 MB" from the server the way it is written in this language. */
fun dec(s: String) = if (cz.rpicore.app.core.i18n.I18n.isEnglish) s else s.replace(Regex("(\\d)\\.(\\d)"), "$1,$2")

/** Date and time of the server ("2026-12-28 17:17:05") the way it is written in this language. */
fun fmtDate(s: String?): String = runCatching { LocalDateTime.parse(s!!.take(19).replace(' ', 'T')) }.getOrNull()
    ?.format(DateTimeFormatter.ofPattern(if (cz.rpicore.app.core.i18n.I18n.isEnglish) "d MMM yyyy, H:mm" else "d. M. yyyy H:mm", cz.rpicore.app.core.i18n.I18n.locale)) ?: "—"

fun dur(s: Long?): String {
    if (s == null) return "—"
    val d = s / 86400; val h = s % 86400 / 3600; val m = s % 3600 / 60
    return when { d > 0 -> "${d} d ${h} h"; h > 0 -> "${h} h ${m} min"; m > 0 -> "$m min"; else -> "$s s" }
}

fun mmss(t: Double?): String { val s = maxOf(0, (t ?: 0.0).toInt()); return "${s / 60}:" + (s % 60).toString().padStart(2, '0') }

private val HM = DateTimeFormatter.ofPattern("H:mm")
private val DHM get() = cz.rpicore.app.core.i18n.I18n.dayFormat()

/** ISO čas serveru („2026-12-03T14:30:00“) → „dnes 14:30“ / „zítra 7:00“ / „3. 12. 9:15“. */
fun fmtWhen(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    val t = runCatching { LocalDateTime.parse(iso.take(19).replace(' ', 'T')) }.getOrNull() ?: return iso
    val today = cz.rpicore.app.core.model.PiTime.today()
    return when (t.toLocalDate()) {
        today -> "dnes " + t.format(HM)
        today.plusDays(1) -> "zítra " + t.format(HM)
        today.minusDays(1) -> "včera " + t.format(HM)
        else -> t.format(DHM)
    }
}

fun fmtEpoch(sec: Long?): String = sec?.let {
    java.time.Instant.ofEpochSecond(it).atZone(cz.rpicore.app.core.model.PiTime.zone).toLocalDateTime().format(DHM)
} ?: "—"

// ---------- obrázky se session cookie

suspend fun decodeBitmap(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}

/** Obrázek ze serveru, který se může teprve stahovat. */
@Stable
class ServerPicture { var img by mutableStateOf<ImageBitmap?>(null); var failed by mutableStateOf(false) }

/** Obrázek ze serveru (snímek kamery, náhled souboru); [refreshMs] > 0 = periodicky obnovovat jen při viditelnosti. */
@Composable
fun rememberServerPicture(path: String, refreshMs: Long = 0): ServerPicture {
    val g = LocalGraph.current
    val p = remember(path) { ServerPicture() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(path, refreshMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (refreshMs <= 0 && p.img != null) return@repeatOnLifecycle     // návrat do aplikace: obrázek už tu je
            while (true) {
                val sep = if ('?' in path) '&' else '?'
                val b = runCatching { g.client.bytes("$path${sep}t=${System.currentTimeMillis()}") }.getOrNull()
                val bm = b?.let { decodeBitmap(it) }
                if (bm != null) { p.img = bm; p.failed = false } else if (p.img == null) p.failed = true
                if (refreshMs <= 0) break
                delay(refreshMs)
            }
        }
    }
    return p
}

@Composable
fun ServerImage(path: String, modifier: Modifier = Modifier, refreshMs: Long = 0, contentScale: ContentScale = ContentScale.Fit, fallback: String = "Obraz není k dispozici") {
    val p = rememberServerPicture(path, refreshMs)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val i = p.img
        when {
            i != null -> Image(i, null, Modifier.fillMaxSize(), contentScale = contentScale)
            p.failed -> CamMessage(fallback)
            else -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp))
        }
    }
}

@Composable
fun CamMessage(text: String, onBlack: Boolean = false) = Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val color = if (onBlack) androidx.compose.ui.graphics.Color(0xFFDADCE0) else MaterialTheme.colorScheme.onSurfaceVariant
    Icon(Icons.Default.VideocamOff, null, tint = color)
    Text(text, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = color)
}

/** The place of the picture with a message instead of it. */
@Composable
fun CamBox(text: String, modifier: Modifier) = Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) { CamMessage(text) }

/** Živý obraz kamery. Na stránce i přes celý displej je to jeden a ten samý stream. */
@Stable
class LiveVideo {
    var img by mutableStateOf<ImageBitmap?>(null); internal set
    var err by mutableStateOf<String?>(null); internal set
    /** Je místo pro obraz na stránce vidět, nebo je odrolované? */
    internal var onScreen by mutableStateOf(true)
}

/**
 * MJPEG (`/rpicore/videostream/mjpeg`) – multipart se čte po snímcích podle značek JPEG SOI/EOI, takže nezáleží na
 * hlavičkách částí. Běží, jen když je kamera zapnutá ([on]) a obraz vidět ([full] = přes celý displej); po chybě se po
 * 3 s obnoví.
 */
@Composable
fun rememberLiveVideo(path: String, on: Boolean, full: Boolean): LiveVideo {
    val g = LocalGraph.current
    val v = remember { LiveVideo() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val want = on && (full || v.onScreen)
    var run by remember { mutableStateOf(on) }
    LaunchedEffect(on) { if (!on) v.img = null }            // po zapnutí by poslední obraz vypadal jako živý
    LaunchedEffect(want) {
        if (!want) delay(1_500)
        run = want
    }
    LaunchedEffect(path, run) {
        if (run) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                try {
                    g.client.stream("$path${if ('?' in path) '&' else '?'}t=${System.currentTimeMillis()}", readTimeoutMs = 15_000) { r ->
                        coroutineScope {
                            // Kreslí se jen nejnovější snímek. Kdyby se čekalo na každý, pomalejší telefon by ukazoval čím dál starší obraz.
                            val newest = Channel<ByteArray>(Channel.CONFLATED)
                            launch(Dispatchers.Default) {
                                for (b in newest) BitmapFactory.decodeByteArray(b, 0, b.size)?.let { v.img = it.asImageBitmap(); v.err = null }
                            }
                            readJpegFrames(r.body.byteStream()) { newest.trySend(it) }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { v.err = "Stream nedostupný" }
                delay(3_000)
            }
        }
    }
    return v
}

/** Tohle místo na stránce ukazuje obraz [v]. */
fun Modifier.shows(v: LiveVideo) = onGloballyPositioned { v.onScreen = !it.boundsInWindow().isEmpty }

/** Obraz [v], nebo proč není; [problem] = co s kamerou hlásí server. */
@Composable
fun LivePicture(v: LiveVideo, problem: String?, zoom: Zoom) {
    val i = v.img
    zoom.aspect = i?.run { width.toFloat() / height }
    // The connection stays open even when the camera gives nothing; the last picture would look like a live one.
    if (problem != null) CamMessage(problem, onBlack = true)
    else if (i != null) Image(i, tr("Živý obraz z kamery"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    else if (v.err != null) CamMessage(v.err!!, onBlack = true) else androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp))
}

private suspend fun readJpegFrames(input: InputStream, onFrame: (ByteArray) -> Unit) {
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
                else if (buf.size() > 8 * 1024 * 1024) { inFrame = false; buf.reset() }
            }
            prev = b
        }
    }
}

// ---------- ExoPlayer pro soubory a živý zvuk (s cookie aktivního endpointu)

@OptIn(UnstableApi::class)
fun buildPlayer(ctx: android.content.Context, g: AppGraph, path: String): ExoPlayer? {
    val url = g.client.activeUrl(path) ?: return null
    val headers = buildMap { g.client.cookieHeader(url)?.let { put("Cookie", it) } }
    val ds = OkHttpDataSource.Factory(g.client.http).setDefaultRequestProperties(headers)
    return ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ds)).build().apply {
        setMediaItem(MediaItem.fromUri(url.toString())); prepare(); playWhenReady = true
    }
}

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(path: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val g = LocalGraph.current
    val player = remember(path) { buildPlayer(ctx, g, path) }
    DisposableEffect(player) { onDispose { player?.release() } }
    if (player == null) { CamMessage("Server není dostupný"); return }
    AndroidView({ PlayerView(it).apply { this.player = player } }, modifier.fillMaxWidth())
}
