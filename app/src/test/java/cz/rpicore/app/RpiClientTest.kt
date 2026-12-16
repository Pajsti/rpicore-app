package cz.rpicore.app

import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.core.net.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class RpiClientTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var client: RpiClient
    private val secrets = object : Secrets {
        override var password: String? = "spravne"
        val cookies = mutableMapOf<String, String>()
        override fun cookie(hostKey: String) = cookies[hostKey]
        override fun setCookie(hostKey: String, value: String?) { if (value == null) cookies.remove(hostKey) else cookies[hostKey] = value }
    }
    private var logins = 0
    private var calls = 0
    private val goodPassword = "spravne"
    private var actionPolicy: SocketPolicy? = null

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val authed = request.getHeader("Cookie") == "rpicore_sess=S1"
                return when (request.path) {
                    "/manifest.webmanifest" -> MockResponse().setBody("""{"id":"/rpicore","name":"rpicore"}""")
                    "/api/login" -> { logins++
                        if (request.body.readUtf8().contains("\"$goodPassword\"")) MockResponse().setBody("""{"ok":true}""").addHeader("Set-Cookie", "rpicore_sess=S1; Path=/; HttpOnly")
                        else MockResponse().setBody("""{"ok":false,"error":"Špatné heslo"}""") }
                    "/api/status" -> if (authed) MockResponse().setBody("""{"modules":{},"host":{"hostname":"pi"}}""") else MockResponse().setResponseCode(401)
                    "/api/call" -> { calls++
                        actionPolicy?.let { MockResponse().setSocketPolicy(it) } ?: MockResponse().setBody("""{"ok":true,"result":1}""") }
                    "/api/locked" -> MockResponse().setResponseCode(429)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val base = Http10.client()
        val ep = EndpointManager(scope, HttpProber(base))
        ep.applySettings(AppSettings(localUrl = server.url("/").toString().trimEnd('/'), tailscaleEnabled = false))
        ep.start()
        val http = base.newBuilder().readTimeout(1, TimeUnit.SECONDS).build()
        client = RpiClient(ep, secrets, http)
        runBlocking { assertNotNull(ep.awaitActive(5_000)) }
    }

    @After fun tearDown() { scope.cancel(); server.shutdown() }

    @Test fun silentReloginOn401() = runBlocking {
        val s = client.get("/api/status")
        assertEquals(1, logins)
        assertTrue(s.toString().contains("pi"))
        client.get("/api/status")
        assertEquals("cookie se znovu použije", 1, logins)
    }

    @Test fun badPasswordDoesNotLoop() = runBlocking {
        secrets.password = "spatne"
        try { client.get("/api/status"); fail() } catch (e: RpiError.InvalidPassword) { }
        try { client.get("/api/status"); fail() } catch (e: RpiError) { }
        assertEquals("po odmítnutí hesla se už nezkouší (zámek serveru)", 1, logins)
        assertEquals(AuthState.InvalidPassword, client.auth.value)
    }

    @Test fun unsafeIsNotRetriedAfterSend() = runBlocking {
        actionPolicy = SocketPolicy.NO_RESPONSE
        try { client.call("fishfeeder", "feed_now", cls = RequestClass.UNSAFE); fail() }
        catch (e: RpiError.Timeout) { assertTrue(e.sent) }
        assertEquals("krmení se nesmí poslat dvakrát", 1, calls)
    }

    @Test fun readIsRetriedAfterTimeout() = runBlocking {
        actionPolicy = SocketPolicy.NO_RESPONSE
        try { client.call("fishfeeder", "get_state"); fail() } catch (e: RpiError.Timeout) { }
        assertEquals(RequestClass.MAX_ATTEMPTS, calls)
    }

    @Test fun everyRequestAsksToCloseConnection() = runBlocking {
        client.get("/api/status")
        repeat(server.requestCount) { assertEquals("close", server.takeRequest().getHeader("Connection")) }
    }

    @Test fun lockedAndNotFound() = runBlocking {
        try { client.get("/api/locked"); fail() } catch (e: RpiError.Locked) { }
        try { client.get("/api/nic"); fail() } catch (e: RpiError.NotFound) { }
    }
}
