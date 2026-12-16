package cz.rpicore.app.service.media

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import cz.rpicore.app.MainActivity
import cz.rpicore.app.R
import cz.rpicore.app.RpicoreApp
import cz.rpicore.app.core.model.MediaState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.ByteArrayOutputStream

/**
 * MediaSessionService (foregroundServiceType=mediaPlayback, spravuje Media3). Zobrazuje MediaStyle notifikaci
 * s obalem/ovládáním a přijímá hardwarovou hlasitost. Stav bere z [MediaHub]; sám si drží lease na polling
 * statusu: 3 s při přehrávání, 10 s v pauze (živá synchronizace i s telefonem v kapse).
 */
@UnstableApi
class RpicoreMediaService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private lateinit var player: RemotePlayer
    private var lease: java.io.Closeable? = null
    private var leaseMs = 0L
    private val placeholder: ByteArray by lazy { renderPlaceholder() }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val g = RpicoreApp.graph
        player = RemotePlayer(Looper.getMainLooper(), g.media, g.scope, { g.settings.current.volumeStep }, ::artwork)
        val open = PendingIntent.getActivity(this, 7,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "media").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player)
            .setId("rpicore")
            .setSessionActivity(open)
            .setBitmapLoader(AuthBitmapLoader())
            .build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_stat_music) })

        scope.launch { g.media.ui.collectLatest { ui ->
            player.refresh()
            val want = when { ui.media?.playing == true -> 3_000L; ui.media?.active == true -> 10_000L; else -> 30_000L }
            if (want != leaseMs) { lease?.close(); lease = g.server.lease(want); leaseMs = want }
        } }
        scope.launch { g.media.volume.volume.collectLatest { player.refresh() } }
        scope.launch { cz.rpicore.app.ui.components.Covers.version.collectLatest { player.refresh() } }
        // Interpolovaná pozice se dopočítává sama; občas přepočítat kvůli notifikaci.
        scope.launch { while (isActive) { delay(15_000); player.refresh() } }
    }

    private fun artwork(b: MediaMetadata.Builder, m: MediaState) {
        when {
            m.cover != null -> b.setArtworkUri(Uri.parse(m.cover))
            !m.radio && m.file != null && RpicoreApp.graph.media.coverSupported == true ->
                b.setArtworkUri(Uri.parse(COVER_SCHEME + "/api/media/cover?file=" + Uri.encode(m.file) +
                    (cz.rpicore.app.ui.components.Covers.version.value.takeIf { it > 0 }?.let { "&v=$it" } ?: "")))
            else -> b.setArtworkData(placeholder, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
    }

    private fun renderPlaceholder(): ByteArray {
        val d = ContextCompat.getDrawable(this, R.drawable.art_placeholder)!!
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 256, 256); d.draw(Canvas(bmp))
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Odebrání z „posledních“ nesmí zrušit ovládání, pokud hraje; jinak skončit.
        if (RpicoreApp.graph.media.ui.value.media?.playing != true) shutdown()
    }

    fun shutdown() {
        session?.run { release() }
        session = null
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        lease?.close()
        scope.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }

    /** Načítá obaly: `rpicore://cover/...` přes autentizovaného klienta (S-2), ostatní (Spotify CDN) přes OkHttp. */
    private inner class AuthBitmapLoader : BitmapLoader {
        override fun supportsMimeType(mimeType: String) = mimeType.startsWith("image/")
        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = done { decode(data) }
        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val f = SettableFuture.create<Bitmap>()
            RpicoreApp.graph.scope.launch(Dispatchers.IO) {
                runCatching {
                    val s = uri.toString()
                    val bytes = if (s.startsWith(COVER_SCHEME)) RpicoreApp.graph.client.bytes(s.removePrefix(COVER_SCHEME))
                    else RpicoreApp.graph.client.http.newCall(Request.Builder().url(s).build()).execute().use { it.body.bytes() }
                    decode(bytes)
                }.onSuccess { f.set(it) }.onFailure { f.setException(it) }
            }
            return f
        }
        private fun decode(data: ByteArray): Bitmap {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, o)
            var sample = 1
            while (o.outWidth / sample > 512 || o.outHeight / sample > 512) sample *= 2
            return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalArgumentException("Neplatný obrázek")
        }
        private fun done(b: () -> Bitmap): ListenableFuture<Bitmap> = SettableFuture.create<Bitmap>().also { f -> runCatching(b).onSuccess { f.set(it) }.onFailure { f.setException(it) } }
    }

    companion object {
        const val COVER_SCHEME = "rpicore://server"
        @Volatile var instance: RpicoreMediaService? = null
            private set
    }
}
