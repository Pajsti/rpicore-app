package cz.rpicore.app.core.net

import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Sonda `GET /manifest.webmanifest` – veřejné, malé, obsahuje `"id":"/rpicore"` → zároveň ověří, že na adrese
 * opravdu běží rpicore (ne cizí zařízení se stejnou IP v cizí Wi-Fi). Neposílá cookie ani heslo.
 */
class HttpProber(base: OkHttpClient) : Prober {
    private val local = base.newBuilder().connectTimeout(1500, TimeUnit.MILLISECONDS).readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(3, TimeUnit.SECONDS).retryOnConnectionFailure(false).eventListenerFactory { okhttp3.EventListener.NONE }.build()
    private val remote = local.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS).build()

    override suspend fun probe(id: EndpointId, base: HttpUrl): ProbeResult = withContext(Dispatchers.IO) {
        val client = if (id == EndpointId.LOCAL) local else remote
        val url = base.resolve("/manifest.webmanifest")!!
        val t0 = System.nanoTime()
        runCatching {
            client.newCall(Request.Builder().url(url).cacheControl(CacheControl.FORCE_NETWORK).header("Cache-Control", "no-cache").build())
                .execute().use { r ->
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (r.code != 200) return@use ProbeResult(false, null, "HTTP ${r.code}")
                    val idField = runCatching { RpiJson.parseToJsonElement(r.body.string())["id"].str }.getOrNull()
                    if (idField != "/rpicore") ProbeResult(false, null, "Na adrese neběží rpicore")
                    else ProbeResult(true, ms, null)
                }
        }.getOrElse { e -> ProbeResult(false, null, describe(e)) }
    }

    private fun describe(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "Neznámý hostitel (Tailscale vypnutý?)"
        is java.net.ConnectException -> "Spojení odmítnuto"
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "Vypršel čas"
        is javax.net.ssl.SSLException -> "Chyba TLS certifikátu"
        else -> e.javaClass.simpleName
    }
}
