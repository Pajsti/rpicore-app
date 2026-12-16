package cz.rpicore.wear

import android.content.Context
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.core.net.MaybeSentIOException
import cz.rpicore.app.core.net.ProbeResult
import cz.rpicore.app.core.net.Relay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.IOException

/**
 * Spojení s telefonem přes Wear Data Layer (Bluetooth, případně cloud). Telefon s appkou RPIcore
 * hlásí schopnost [Relay.CAP_PHONE]; požadavky jdou přes `MessageClient.sendRequest`.
 */
class PhoneLink(context: Context) {
    private val caps = Wearable.getCapabilityClient(context)
    private val messages = Wearable.getMessageClient(context)
    @Volatile private var cached: Node? = null
    @Volatile private var cachedAt = 0L

    init {
        caps.addListener({ info -> cached = pick(info.nodes); cachedAt = System.currentTimeMillis() }, Relay.CAP_PHONE)
    }

    private fun pick(nodes: Set<Node>): Node? = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()

    suspend fun phone(): Node? {
        val now = System.currentTimeMillis()
        if (cached != null && now - cachedAt < 60_000) return cached
        val n = runCatching { pick(caps.getCapability(Relay.CAP_PHONE, CapabilityClient.FILTER_REACHABLE).await().nodes) }.getOrNull()
        cached = n; cachedAt = now
        return n
    }

    /** Odešle požadavek telefonu. [NotSent] = určitě nedoručeno (bezpečné opakovat). */
    suspend fun request(path: String, data: ByteArray, timeoutMs: Long): ByteArray {
        val node = phone() ?: throw NotSent("Telefon s appkou RPIcore není připojený")
        return try {
            withTimeout(timeoutMs) { messages.sendRequest(node.id, path, data).await() }
        } catch (e: TimeoutCancellationException) {
            throw MaybeSentIOException("Telefon neodpověděl")
        } catch (e: ApiException) {
            cached = null
            // 4000 TARGET_NODE_NOT_CONNECTED, 4004 DUPLICATE_LISTENER … – nic nedoručeno.
            if (e.statusCode in 4000..4010) throw NotSent("Telefon nedostupný (${e.statusCode})")
            throw MaybeSentIOException("Chyba spojení s telefonem (${e.statusCode})")
        }
    }

    suspend fun ping(withPassword: Boolean = false): Relay.Ping? = runCatching {
        Relay.decodePing(request(if (withPassword) Relay.PATH_SYNC else Relay.PATH_PING, ByteArray(0), 8_000))
    }.getOrNull()

    suspend fun probe(): ProbeResult {
        val t0 = System.nanoTime()
        val p = runCatching { Relay.decodePing(request(Relay.PATH_PING, ByteArray(0), 8_000)) }
            .getOrElse { return ProbeResult(false, null, it.message ?: "Telefon nedostupný") }
        lastPing = p
        return if (p.reachable) ProbeResult(true, (System.nanoTime() - t0) / 1_000_000, null)
        else ProbeResult(false, null, "Telefon nedosáhne na RPIcore")
    }

    @Volatile var lastPing: Relay.Ping? = null
        private set

    /** OkHttp interceptor: požadavky na `http://rpicore-phone/…` nejdou do sítě, ale přes telefon. */
    val interceptor = Interceptor { chain ->
        val req = chain.request()
        if (req.url.host != PHONE_HOST) return@Interceptor chain.proceed(req)
        val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readByteArray() }
        val pathQ = req.url.encodedPath + (req.url.encodedQuery?.let { "?$it" } ?: "")
        val timeout = chain.readTimeoutMillis().toLong().coerceIn(5_000, 60_000)
        val out = Relay.encode(Relay.Req(req.method, pathQ, req.body?.contentType()?.toString(), body, timeout))
        val raw = try {
            runBlocking { request(Relay.PATH_HTTP, out, timeout + 5_000) }
        } catch (e: NotSent) {
            throw IOException(e.message)
        }
        val r = Relay.decodeResp(raw)
        when (r.code) {
            Relay.CODE_UNREACHABLE -> throw IOException(r.error ?: "Telefon nedosáhne na RPIcore")
            Relay.CODE_MAYBE_SENT -> throw MaybeSentIOException(r.error ?: "Výsledek neznámý")
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(r.code).message("relay")
            .apply { r.contentType?.let { header("Content-Type", it) } }
            .body(r.body.toResponseBody(r.contentType?.toMediaTypeOrNull())).build()
    }

    class NotSent(msg: String) : Exception(msg)

    companion object {
        val PHONE_HOST: String = cz.rpicore.app.core.net.EndpointManager.PHONE_BASE.host
        fun isPhone(id: EndpointId) = id == EndpointId.PHONE
    }
}
