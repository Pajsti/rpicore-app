package cz.rpicore.app.service.wear

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.WearableListenerService
import cz.rpicore.app.RpicoreApp
import cz.rpicore.app.core.net.Redact
import cz.rpicore.app.core.net.Relay
import cz.rpicore.app.core.net.RequestClass
import cz.rpicore.app.core.net.RpiError
import kotlinx.coroutines.async
import kotlinx.coroutines.tasks.asTask
import java.io.ByteArrayOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Most pro hodinky (Wear Data Layer). Hodinky bez vlastní cesty k RPIcore (jen Bluetooth k telefonu)
 * pošlou HTTP požadavek sem a telefon ho provede svým klientem – vlastní endpoint i přihlášení.
 * Data Layer doručuje jen aplikaci se stejným ID a podpisem, cizí aplikace sem nedosáhne.
 */
class WearRelayService : WearableListenerService() {

    override fun onRequest(nodeId: String, path: String, request: ByteArray): Task<ByteArray>? {
        val g = RpicoreApp.graph
        return when (path) {
            Relay.PATH_HTTP -> g.scope.async { Relay.encode(handle(Relay.decodeReq(request))) }.asTask()
            Relay.PATH_PING -> g.scope.async { Relay.encode(ping(withPassword = false)) }.asTask()
            Relay.PATH_SYNC -> g.scope.async { Relay.encode(ping(withPassword = true)) }.asTask()
            Relay.PATH_WLED -> g.scope.async { Relay.encode(wled(Relay.decodeReq(request))) }.asTask()
            else -> null
        }
    }

    private suspend fun ping(withPassword: Boolean): Relay.Ping {
        val g = RpicoreApp.graph
        val s = g.settings.current
        val active = g.endpoints.awaitActive(4_000)
        return Relay.Ping(
            reachable = active != null, via = active?.first?.label,
            localUrl = s.localUrl, tailscaleUrl = s.tailscaleUrl, localEnabled = s.localEnabled, tailscaleEnabled = s.tailscaleEnabled,
            wledUrl = s.wledUrl, password = if (withPassword) g.credentials.password else null,
        )
    }

    private suspend fun handle(req: Relay.Req): Relay.Resp {
        if (!Relay.allowed(req.method, req.path)) return json(403, """{"ok":false,"error":"Na hodinkách nedostupné"}""")
        val cls = if (req.method == "GET") RequestClass.READ else RequestClass.UNSAFE
        return try {
            val r = RpicoreApp.graph.client.raw(req.method, req.path, req.body, req.contentType, cls, req.timeoutMs?.coerceIn(1_000, 60_000))
            var body = r.body
            var ct = r.contentType
            if (body.size > Relay.MAX_BODY && ct.orEmpty().startsWith("image/")) {
                shrink(body)?.let { body = it; ct = "image/jpeg" }
            }
            if (body.size > Relay.MAX_BODY) json(413, """{"ok":false,"error":"Odpověď je pro hodinky příliš velká"}""")
            else Relay.Resp(r.code, ct, body)
        } catch (e: RpiError) {
            Redact.d(TAG, "${req.method} ${req.path.substringBefore('?')} -> ${e.javaClass.simpleName}")
            when (e) {
                is RpiError.Unreachable -> Relay.Resp(Relay.CODE_UNREACHABLE, null, ByteArray(0), e.message)
                is RpiError.Timeout -> Relay.Resp(if (e.sent) Relay.CODE_MAYBE_SENT else Relay.CODE_UNREACHABLE, null, ByteArray(0), e.message)
                is RpiError.Unauthorized, is RpiError.InvalidPassword -> json(401, """{"ok":false,"error":"Telefon není přihlášený"}""")
                is RpiError.Forbidden -> json(403, cz.rpicore.app.core.json.jsonObjectOf("ok" to false, "perm" to e.perm).toString())
                is RpiError.NotFound -> json(404, """{"ok":false}""")
                is RpiError.Locked -> json(429, """{"ok":false}""")
                is RpiError.Server -> json(e.code, """{"ok":false}""")
                else -> json(502, """{"ok":false}""")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Relay.Resp(Relay.CODE_MAYBE_SENT, null, ByteArray(0), e.javaClass.simpleName)
        }
    }

    /** WLED JSON API z domácí sítě telefonu (jen [Relay.wledAllowed] cesty, jen lokální adresa WLED). */
    private suspend fun wled(req: Relay.Req): Relay.Resp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val base = cz.rpicore.app.core.net.CleartextPolicy.validateBase(RpicoreApp.graph.settings.current.wledUrl).getOrNull()
        if (base == null || !Relay.wledAllowed(req.path)) return@withContext json(403, """{"ok":false}""")
        val url = base.resolve(req.path) ?: return@withContext json(400, """{"ok":false}""")
        val body = req.body?.toRequestBody("application/json".toMediaType())
        val call = wledHttp.newCall(okhttp3.Request.Builder().url(url).method(req.method, if (req.method == "GET") null else body ?: ByteArray(0).toRequestBody()).build())
        try {
            call.execute().use { r ->
                val b = r.body.bytes()
                if (b.size > Relay.MAX_BODY) json(413, """{"ok":false}""") else Relay.Resp(r.code, r.header("Content-Type"), b)
            }
        } catch (e: java.io.IOException) {
            Relay.Resp(if (req.method == "GET") Relay.CODE_UNREACHABLE else Relay.CODE_MAYBE_SENT, null, ByteArray(0), "WLED neodpovídá")
        }
    }

    private val wledHttp by lazy {
        cz.rpicore.app.core.net.Http10.client().newBuilder().connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    private fun json(code: Int, s: String) = Relay.Resp(code, "application/json", s.toByteArray())

    /** Obrázek (snímek kamery, obal alba) zmenšený pro displej hodinek – 454 px a JPEG pod limit zprávy. */
    private fun shrink(src: ByteArray): ByteArray? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(src, 0, src.size, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= TARGET_PX) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(src, 0, src.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = TARGET_PX.toFloat() / maxOf(bmp.width, bmp.height)
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        var q = 85
        var out: ByteArray
        do {
            out = ByteArrayOutputStream().use { b.compress(Bitmap.CompressFormat.JPEG, q, it); it.toByteArray() }
            q -= 15
        } while (out.size > Relay.MAX_BODY && q > 20)
        out
    }.getOrNull()

    private companion object {
        const val TAG = "WearRelay"
        const val TARGET_PX = 454
    }
}
