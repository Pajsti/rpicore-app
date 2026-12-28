package cz.rpicore.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.net.RpiClient
import cz.rpicore.app.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Obaly písniček z `GET /api/media/cover?file=` (nahraný obal, jinak obal vložený v souboru).
 * Paměťová cache i pro „bez obalu“, aby knihovna neposílala stejné dotazy znovu; Pi Zero obsluhuje
 * nejvýš 3 načítání naráz.
 */
object Covers {
    /** Obrázek zmenšený pro velikost [px]; [FULL] = větší už na serveru není. Bez [img] = písnička obal nemá. */
    private class Entry(val img: ImageBitmap?, val px: Int) {
        val kb = 1 + (img?.asAndroidBitmap()?.allocationByteCount ?: 0) / 1024
    }
    private const val FULL = Int.MAX_VALUE
    private val cache = object : LruCache<String, Entry>(24 * 1024) {
        override fun sizeOf(key: String, value: Entry) = value.kb
    }
    private val gate = Semaphore(3)
    /** Zvýší se po nahrání/odebrání obalu – překreslí obrázky i obal v oznámení. */
    val version = MutableStateFlow(0)

    /** Obal, který už je stažený – třeba i menší, než je potřeba (ostřejší pak dodá [load]). */
    fun cached(file: String): ImageBitmap? = cache.get(file)?.img

    suspend fun load(client: RpiClient, file: String, maxPx: Int): ImageBitmap? =
        get(file, maxPx) { client.bytes("/api/media/cover?file=" + Uri.encode(file)) }

    private suspend fun get(key: String, maxPx: Int, fetch: suspend () -> ByteArray): ImageBitmap? {
        fun ready() = cache.get(key)?.takeIf { it.px >= maxPx }
        ready()?.let { return it.img }
        return gate.withPermit {
            ready()?.let { return@withPermit it.img }
            val e = try {
                val bytes = fetch()
                withContext(Dispatchers.Default) { decode(bytes, maxPx) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: cz.rpicore.app.core.net.RpiError.NotFound) { Entry(null, FULL)
            } catch (e: Exception) { return@withPermit null }      // síťová chyba: nepamatovat, zkusí se příště
            // Stejný obal se mohl mezitím stáhnout ve větší velikosti.
            if ((cache.get(key)?.px ?: 0) < e.px) cache.put(key, e)
            e.img
        }
    }

    /** Obal ze Spotify Connect: URL z CDN Spotify (jen https://i.scdn.co). */
    suspend fun loadUrl(url: String, maxPx: Int): ImageBitmap? {
        if (!url.startsWith("https://i.scdn.co/")) return null
        return get(url, maxPx) {
            withContext(Dispatchers.IO) {
                (java.net.URL(url).openConnection() as java.net.HttpURLConnection).run {
                    connectTimeout = 8000; readTimeout = 8000
                    try { inputStream.use { it.readBytes() } } finally { disconnect() }
                }
            }
        }
    }

    fun invalidate(file: String) { cache.remove(file); version.value++ }

    private fun decode(data: ByteArray, maxPx: Int): Entry {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= maxPx && o.outHeight / (sample * 2) >= maxPx) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
        return Entry(bmp?.asImageBitmap(), if (sample == 1) FULL else maxPx)
    }

    /** Vybraný obrázek → čtverec max. 512 px, JPEG, base64 pro `media.set_cover`. */
    fun encodeForUpload(ctx: Context, uri: Uri): String {
        val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val m = maxOf(info.size.width, info.size.height)
            if (m > 2048) d.setTargetSampleSize(m / 1024)
        }
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = if (side > 512) Bitmap.createScaledBitmap(square, 512, 512, true) else square
        val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}

/** Obal písničky; bez obalu (nebo pro rádio) ikona [fallback]. */
@Composable
fun CoverArt(file: String?, size: Dp, modifier: Modifier = Modifier, fallback: ImageVector = Icons.Default.MusicNote, url: String? = null) {
    val g = LocalGraph.current
    val ver by Covers.version.collectAsState()
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val key = url ?: file
    var img by remember(key, ver) { mutableStateOf(key?.let { Covers.cached(it) }) }
    LaunchedEffect(key, ver, px) {
        when { url != null -> Covers.loadUrl(url, px); file != null -> Covers.load(g.client, file, px); else -> null }?.let { img = it }
    }
    Box(modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(fallback, null, Modifier.size(size * 0.45f), tint = MaterialTheme.colorScheme.primary)
    }
}
