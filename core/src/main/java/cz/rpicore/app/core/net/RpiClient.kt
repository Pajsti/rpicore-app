package cz.rpicore.app.core.net

import cz.rpicore.app.core.media.GrowingFile
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.jsonObjectOf
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.json.toJsonElement
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Síťová chyba, po které požadavek už mohl dorazit na server (např. relé přes telefon vypršelo až po
 * předání). [RpiClient] ji počítá jako [RpiError.Timeout] se `sent = true` → UNSAFE akce se neopakují.
 */
open class MaybeSentIOException(message: String) : IOException(message)

/** Úložiště hesla a session cookie (v appce [cz.rpicore.app.core.data.CredentialStore]). */
interface Secrets {
    var password: String?
    fun cookie(hostKey: String): String?
    fun setCookie(hostKey: String, value: String?)
}

sealed interface AuthState {
    data object Unknown : AuthState
    data object Ok : AuthState
    data object NeedPassword : AuthState
    data object InvalidPassword : AuthState
    data class Locked(val untilMs: Long) : AuthState
}

/**
 * HTTP klient rpicore (ARCHITECTURE §5). Server: HTTP/1.0, cookie `rpicore_sess`, chyby modulů s HTTP 200.
 * Base URL se bere pro každý požadavek z [EndpointManager] – repozitáře o endpointech nevědí.
 */
class RpiClient(
    private val endpoints: EndpointManager,
    private val secrets: Secrets,
    base: OkHttpClient = OkHttpClient(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val sent: MutableMap<Call, Boolean> = Collections.synchronizedMap(WeakHashMap())

    /** Sdílený klient (i pro MJPEG, SSE, ExoPlayer) – cookie se přidává ručně podle hostitele. */
    val http: OkHttpClient = base.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .retryOnConnectionFailure(false) // opakování řídí RetryPolicy, ne OkHttp (UNSAFE!)
        .eventListenerFactory {
            object : EventListener() {
                override fun requestHeadersEnd(call: Call, request: Request) { sent[call] = true }
            }
        }
        .build()

    private val _auth = MutableStateFlow<AuthState>(AuthState.Unknown)
    val auth: StateFlow<AuthState> = _auth.asStateFlow()

    private val loginLocks = ConcurrentHashMap<String, Mutex>()

    // ---------------------------------------------------------------- veřejné API

    suspend fun get(path: String, cls: RequestClass = RequestClass.READ, timeoutMs: Long? = null): JsonElement =
        exec(path, cls, timeoutMs, { url -> Request.Builder().url(url).get() }) { r -> parseJson(r, path).also(::checkOk) }

    suspend fun post(path: String, body: JsonElement = JsonObject(emptyMap()), cls: RequestClass, timeoutMs: Long? = null): JsonObject =
        exec(path, cls, timeoutMs, { url -> Request.Builder().url(url).post(body.toString().toRequestBody(JSON)) }) { r ->
            (parseJson(r, path) as? JsonObject ?: throw RpiError.Protocol("očekáván objekt")).also(::checkOk)
        }

    /** Jako [post], ale tělo jsou samotná data (zvuk). */
    suspend fun postBytes(path: String, body: ByteArray, cls: RequestClass): JsonObject =
        exec(path, cls, null, { url -> Request.Builder().url(url).post(body.toRequestBody(BYTES)) }) { r ->
            (parseJson(r, path) as? JsonObject ?: throw RpiError.Protocol("očekáván objekt")).also(::checkOk)
        }

    /** Generické RPC `POST /api/call` → `result`. */
    suspend fun call(
        module: String, method: String, args: List<Any?> = emptyList(), kwargs: Map<String, Any?>? = null,
        cls: RequestClass = RequestClass.READ, timeoutMs: Long? = null,
    ): JsonElement {
        val body = buildMap<String, Any?> {
            put("module", module); put("method", method); put("args", args)
            if (!kwargs.isNullOrEmpty()) put("kwargs", kwargs)
        }.toJsonElement()
        return post("/api/call", body, cls, timeoutMs)["result"] ?: kotlinx.serialization.json.JsonNull
    }

    suspend fun bytes(path: String, cls: RequestClass = RequestClass.READ): ByteArray =
        exec(path, cls, null, { url -> Request.Builder().url(url).get() }) { r ->
            val ct = r.header("Content-Type").orEmpty()
            if (ct.startsWith("application/json")) checkOk(parseJson(r, path))
            r.body.bytes()
        }

    /**
     * Stáhne soubor rovnou na disk, po kouskách. Zrušení korutiny stahování ukončí, ať zbytečně nebere data.
     * Záznam v menší kvalitě vzniká až při stahování a délku nemá předem; že dorazil celý, se pozná podle
     * značky na konci.
     */
    suspend fun download(path: String, to: GrowingFile) = closing(http) { client ->
        exec(path, RequestClass.READ, null, { url -> Request.Builder().url(url).get() }, client) { r ->
            if (r.header("Content-Type").orEmpty().startsWith("application/json")) {
                checkOk(parseJson(r, path)); throw RpiError.Protocol("místo souboru přišla jiná odpověď")
            }
            to.attempt(r.body.contentLength())
            var tail = ByteArray(0)
            val input = r.body.byteStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                to.write(buf, n)
                tail = (tail + buf.copyOfRange((n - CLIP_END.size).coerceAtLeast(0), n)).let { it.copyOfRange((it.size - CLIP_END.size).coerceAtLeast(0), it.size) }
            }
            if (r.body.contentLength() < 0 && !tail.contentEquals(CLIP_END)) throw java.io.EOFException("konec chybí, přišlo ${to.length} B")
        }
    }

    suspend fun download(path: String, to: java.io.File) = GrowingFile().let { f ->
        f.start(to, to)
        try { download(path, f) } finally { f.stop() }
    }

    /**
     * Zrušení korutiny (konec hlídání, odchod z obrazovky, přepnutí na jiný záznam) spojení hned zavře – čekající čtení
     * by samo o zrušení nevědělo.
     */
    private suspend fun <T> closing(client: OkHttpClient, work: suspend (OkHttpClient) -> T): T = coroutineScope {
        val open = AtomicReference<Call?>()
        val c = client.newBuilder().addInterceptor { chain -> open.set(chain.call()); chain.proceed(chain.request()) }.build()
        val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { open.get()?.cancel() } }
        try { work(c) } catch (e: Exception) {
            ensureActive() // přerušené čtení po zrušení není chyba spojení
            throw e
        } finally { closer.cancel() }
    }

    /**
     * Libovolný požadavek s nezpracovanou odpovědí (relé pro hodinky). HTTP kódy 403/404/5xx se hlásí jako
     * [RpiError], 401 řeší přihlášení stejně jako ostatní volání.
     */
    suspend fun raw(method: String, path: String, body: ByteArray?, contentType: String?, cls: RequestClass, timeoutMs: Long? = null): RawResponse =
        exec(path, cls, timeoutMs, { url ->
            val rb = body?.toRequestBody(contentType?.toMediaTypeOrNull())
                ?: if (method in setOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody(JSON) else null
            Request.Builder().url(url).method(method, rb)
        }) { r -> RawResponse(r.code, r.header("Content-Type"), r.body.bytes()) }

    class RawResponse(val code: Int, val contentType: String?, val body: ByteArray)

    /**
     * Dlouhý stream (MJPEG, SSE). [read] odpověď čte mimo hlavní vlákno, zrušení korutiny ho hned ukončí.
     * Reconnect si streamy řídí samy. [readTimeoutMs] 0 = bez limitu.
     */
    suspend fun <T> stream(path: String, readTimeoutMs: Long = 0, headers: Map<String, String> = emptyMap(), read: suspend (Response) -> T): T =
        closing(http.newBuilder().readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS).build()) { client ->
            withContext(Dispatchers.IO) {
                exec(path, RequestClass.READ, null, { url ->
                    Request.Builder().url(url).get().apply { headers.forEach { (k, v) -> header(k, v) } }
                }, client = client, keepOpen = true) { r ->
                    if (r.header("Content-Type").orEmpty().startsWith("application/json")) {
                        val j = parseJson(r, path); r.close(); checkOk(j)
                        throw RpiError.Protocol("stream nedostupný")
                    }
                    r
                }.use { read(it) }
            }
        }

    /** Ruční přihlášení z UI. Při úspěchu uloží heslo. */
    suspend fun login(password: String) {
        val (_, base) = endpoints.awaitActive() ?: throw RpiError.Unreachable()
        doLogin(base, password)
        secrets.password = password
    }

    suspend fun logout() {
        runCatching { post("/api/logout", cls = RequestClass.IDEMPOTENT_WRITE) }
        endpoints.state.value.configs.values.mapNotNull { it.base }.forEach { secrets.setCookie(hostKey(it), null) }
        secrets.password = null
        _auth.value = AuthState.NeedPassword
    }

    /** Hlavičky pro komponenty, které si dělají požadavky samy (ExoPlayer, WebView ne). */
    fun cookieHeader(base: HttpUrl): String? = secrets.cookie(hostKey(base))?.let { "$COOKIE=$it" }

    fun activeUrl(path: String): HttpUrl? = endpoints.state.value.activeBase?.resolve(path)

    fun markAuthOk() { if (_auth.value != AuthState.Ok) _auth.value = AuthState.Ok }

    // ---------------------------------------------------------------- jádro

    /** Čtení těla odpovědi je blokující → vše mimo hlavní vlákno (jinak NetworkOnMainThreadException). */
    private suspend fun <T> exec(
        path: String, cls: RequestClass, timeoutMs: Long?,
        build: (HttpUrl) -> Request.Builder,
        client: OkHttpClient = http, keepOpen: Boolean = false,
        parse: (Response) -> T,
    ): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { execIo(path, cls, timeoutMs, build, client, keepOpen, parse) }

    private suspend fun <T> execIo(
        path: String, cls: RequestClass, timeoutMs: Long?,
        build: (HttpUrl) -> Request.Builder,
        client: OkHttpClient, keepOpen: Boolean,
        parse: (Response) -> T,
    ): T {
        var attempt = 0
        var reauthed = false
        while (true) {
            val (id, base) = endpoints.awaitActive()
                ?: throw RpiError.Unreachable(if (endpoints.state.value.anyConfigured) "Server neodpovídá" else "Není nastaven server")
            val url = base.resolve(path) ?: throw RpiError.Protocol("neplatná cesta $path")
            if (!CleartextPolicy.isAllowed(url)) throw RpiError.Protocol("http:// mimo lokální síť je zakázáno")
            val req = build(url).apply { cookieHeader(base)?.let { header("Cookie", it) } }.build()
            try {
                val c = if (timeoutMs != null) client.newBuilder().readTimeout(timeoutMs, TimeUnit.MILLISECONDS).callTimeout(timeoutMs + 5_000, TimeUnit.MILLISECONDS).build() else client
                val resp = await(c, req, id)
                endpoints.reportSuccess(id)
                var close = true
                try {
                    storeCookie(base, resp)
                    when (resp.code) {
                        401 -> {
                            if (reauthed) { _auth.value = AuthState.NeedPassword.takeIf { secrets.password == null } ?: _auth.value; throw RpiError.Unauthorized() }
                            resp.close()
                            ensureLogin(base, req.header("Cookie"))
                            reauthed = true
                            continue // 401 = server nic neprovedl → bezpečné opakovat u všech tříd
                        }
                        403 -> throw RpiError.Forbidden(runCatching { parseJson(resp, path)["perm"].str }.getOrNull())
                        429 -> throw RpiError.Locked(clock() + LOCK_MS)
                        404 -> throw RpiError.NotFound(path)
                        in 500..599 -> throw RpiError.Server(resp.code)
                    }
                    markAuthOk()
                    val out = try { parse(resp) } catch (e: IOException) {
                        // Spojení spadlo uprostřed odpovědi (slabý signál) – čtení se zkusí znovu.
                        if (e !is java.net.SocketException && e !is java.net.SocketTimeoutException && e !is java.net.ProtocolException && e !is java.io.EOFException) throw e
                        Redact.d(TAG, "${req.method} ${url.encodedPath} cut off: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
                        throw RpiError.Timeout(sent = true)
                    }
                    if (keepOpen && out === resp) close = false
                    return out
                } finally {
                    if (close) resp.close()
                }
            } catch (e: RpiError) {
                if (RetryPolicy.shouldRetry(cls, e, attempt)) {
                    Redact.d(TAG, "retry ${req.method} ${url.encodedPath} after ${e.javaClass.simpleName}")
                    delay(RequestClass.BACKOFF_MS[attempt.coerceAtMost(RequestClass.BACKOFF_MS.lastIndex)])
                    attempt++
                    continue
                }
                throw e
            }
        }
    }

    private suspend fun await(client: OkHttpClient, req: Request, id: EndpointId): Response {
        val call = client.newCall(req)
        return try {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onResponse(call: Call, response: Response) = cont.resume(response)
                    override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                })
            }
        } catch (e: IOException) {
            val wasSent = sent.remove(call) == true || e is MaybeSentIOException
            endpoints.reportFailure(id, e.javaClass.simpleName)
            Redact.d(TAG, "${req.method} ${req.url.encodedPath} failed sent=$wasSent: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
            throw if (wasSent) RpiError.Timeout(sent = true) else RpiError.Unreachable()
        } finally {
            sent.remove(call)
        }
    }

    /** Jediný in-flight login na hostitele; po odmítnutí hesla se už nic nezkouší (zámek serveru 5/300 s). */
    private suspend fun ensureLogin(base: HttpUrl, cookieUsed: String?) {
        val key = hostKey(base)
        loginLocks.getOrPut(key) { Mutex() }.withLock {
            // Jiná korutina se mezitím přihlásila → stačí zopakovat požadavek.
            val now = cookieHeader(base)
            if (now != null && now != cookieUsed) return
            when (val st = _auth.value) {
                is AuthState.Locked -> if (clock() < st.untilMs) throw RpiError.Locked(st.untilMs)
                AuthState.InvalidPassword -> throw RpiError.InvalidPassword()
                else -> Unit
            }
            val pw = secrets.password ?: run { _auth.value = AuthState.NeedPassword; throw RpiError.Unauthorized() }
            doLogin(base, pw)
        }
    }

    private suspend fun doLogin(base: HttpUrl, password: String): Unit = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val url = base.resolve("/api/login")!!
        val body = jsonObjectOf("password" to password, "remember" to true).toString().toRequestBody(JSON)
        val id = endpoints.state.value.active ?: EndpointId.LOCAL
        await(http, Request.Builder().url(url).post(body).build(), id).use { resp ->
            when (resp.code) {
                429 -> { val until = clock() + LOCK_MS; _auth.value = AuthState.Locked(until); throw RpiError.Locked(until) }
                200 -> {
                    val ok = runCatching { RpiJson.parseToJsonElement(resp.body.string())["ok"].bool }.getOrNull() == true
                    if (!ok) { _auth.value = AuthState.InvalidPassword; throw RpiError.InvalidPassword() }
                    storeCookie(base, resp)
                    _auth.value = AuthState.Ok
                    Redact.d(TAG, "login ok @${base.host}")
                }
                else -> throw RpiError.Server(resp.code)
            }
        }
    }

    private fun storeCookie(base: HttpUrl, resp: Response) {
        for (h in resp.headers("Set-Cookie")) {
            val first = h.substringBefore(';')
            if (first.substringBefore('=').trim() != COOKIE) continue
            val v = first.substringAfter('=').trim()
            val expired = h.contains("Max-Age=0", ignoreCase = true) || v.isEmpty()
            secrets.setCookie(hostKey(base), if (expired) null else v)
        }
    }

    private fun parseJson(r: Response, path: String): JsonElement {
        val text = r.body.string()
        return runCatching { RpiJson.parseToJsonElement(text) }.getOrElse { throw RpiError.Protocol("$path: ${it.message?.take(80)}") }
    }

    private fun checkOk(j: JsonElement) {
        if (j is JsonObject && j["ok"].bool == false) throw RpiError.Module(j["error"].str ?: "Operace selhala")
    }

    fun invalidPasswordAcknowledged() { if (_auth.value == AuthState.InvalidPassword) _auth.value = AuthState.Unknown }

    companion object {
        /** Konec záznamu v menší kvalitě (prázdný element Matrosky, viz `camera/saver.py` na serveru). */
        val CLIP_END = byteArrayOf(0xEC.toByte(), 0x8B.toByte()) + "rpicore-end".toByteArray()
        const val COOKIE = "rpicore_sess"
        const val LOCK_MS = 60_000L
        private const val TAG = "RpiClient"
        private val JSON = "application/json".toMediaType()
        private val BYTES = "application/octet-stream".toMediaType()
        fun hostKey(u: HttpUrl) = "${u.scheme}://${u.host}:${u.port}"
    }
}
