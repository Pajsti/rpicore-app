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
import okio.Buffer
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
    private val clip = ByteArray(300_000) { (it * 7).toByte() }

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
                    "/clip/full" -> { calls++; MockResponse().setBody(Buffer().write(clip)) }
                    // menší kvalita: délka předem není, spojení se na konci zavře
                    "/clip/low", "/clip/cut" -> { calls++
                        MockResponse().setBody(Buffer().write(clip).apply { if (request.path == "/clip/low") write(RpiClient.CLIP_END) })
                            .removeHeader("Content-Length").setSocketPolicy(SocketPolicy.DISCONNECT_AT_END) }
                    "/clip/slow" -> { calls++; MockResponse().setBody(Buffer().write(clip)).throttleBody(20_000, 100, TimeUnit.MILLISECONDS) }
                    "/clip/error" -> MockResponse().setBody("""{"ok":false,"error":"Soubor nenalezen"}""").addHeader("Content-Type", "application/json")
                    "/api/cut" -> { calls++ // první odpověď se přeruší v půlce
                        MockResponse().setBody("""{"ok":true,"text":"${"x".repeat(50_000)}"}""")
                            .setSocketPolicy(if (calls == 1) SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY else SocketPolicy.KEEP_OPEN) }
                    "/stream" -> MockResponse().setBody("data: 1\n\ndata: 2\n\n").throttleBody(9, 3, TimeUnit.SECONDS)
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

    @Test fun cancelledStreamIsClosedAtOnce() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            client.stream("/stream") { r -> val s = r.body.source(); while (true) { s.readUtf8Line() ?: break; first.complete(Unit) } }
        }
        withTimeout(5_000) { first.await() }
        val t = System.nanoTime()
        job.cancelAndJoin() // další řádek přijde až za 3 s
        assertTrue((System.nanoTime() - t) / 1_000_000 < 1_500)
    }

    @Test fun silentReloginOn401() = runBlocking {
        val s = client.get("/api/status")
        assertEquals(1, logins)
        assertTrue(s.toString().contains("pi"))
        client.get("/api/status")
        assertEquals("cookie se znovu použije", 1, logins)
    }

    @Test fun downloadsToDiskAndKnowsWhenSomethingIsMissing() = runBlocking {
        val f = java.io.File.createTempFile("clip", null).apply { deleteOnExit() }
        client.download("/clip/full", f); assertArrayEquals(clip, f.readBytes())
        client.download("/clip/low", f); assertArrayEquals(clip + RpiClient.CLIP_END, f.readBytes())
        calls = 0
        try { client.download("/clip/cut", f); fail() } catch (e: RpiError.Timeout) { }
        assertEquals("uříznuté stahování se zkusí znovu", RequestClass.MAX_ATTEMPTS, calls)
        try { client.download("/clip/error", f); fail() } catch (e: RpiError) { }
        // zrušení (přepnutí na jiný záznam) skončí hned, ne až po stažení zbytku (1,5 s)
        val job = launch(Dispatchers.Default) { client.download("/clip/slow", f) }
        delay(400); val t = System.nanoTime(); job.cancelAndJoin()
        assertTrue((System.nanoTime() - t) / 1_000_000 < 500)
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

    @Test fun answerCutInTheMiddleIsRetriedOnlyForReads() = runBlocking {
        assertTrue(client.bytes("/api/cut").size > 50_000)
        assertEquals(2, calls)
        calls = 0
        try { client.post("/api/cut", cls = RequestClass.UNSAFE); fail() } catch (e: RpiError.Timeout) { assertTrue(e.sent) }
        assertEquals(1, calls)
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
