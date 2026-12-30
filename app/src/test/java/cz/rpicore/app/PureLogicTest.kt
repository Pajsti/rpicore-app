package cz.rpicore.app

import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.core.data.EndpointMode
import cz.rpicore.app.core.net.*
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.Decision
import cz.rpicore.app.service.events.NotificationPolicy
import cz.rpicore.app.service.events.RpiEvent
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class RetryPolicyTest {
    @Test fun unsafeIsNeverRetriedAfterSend() {
        assertFalse(RetryPolicy.shouldRetry(RequestClass.UNSAFE, RpiError.Timeout(sent = true), 0))
        assertFalse(RetryPolicy.shouldRetry(RequestClass.TOGGLE, RpiError.Timeout(sent = true), 0))
        assertFalse(RetryPolicy.shouldRetry(RequestClass.UNSAFE, RpiError.Server(503), 0))
    }
    @Test fun anythingIsRetriedWhenNothingWasSent() {
        for (c in RequestClass.entries) {
            assertTrue(c.name, RetryPolicy.shouldRetry(c, RpiError.Unreachable(), 0))
            assertTrue(c.name, RetryPolicy.shouldRetry(c, RpiError.Timeout(sent = false), 1))
        }
    }
    @Test fun readsAndIdempotentWritesRetryAfterSend() {
        assertTrue(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Timeout(sent = true), 0))
        assertTrue(RetryPolicy.shouldRetry(RequestClass.IDEMPOTENT_WRITE, RpiError.Server(502), 0))
        assertFalse(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Server(404), 0))
    }
    @Test fun attemptsAreBounded() {
        assertFalse(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Unreachable(), RequestClass.MAX_ATTEMPTS - 1))
    }
    @Test fun applicationErrorsAreNotRetried() {
        assertFalse(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Module("x"), 0))
        assertFalse(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Unauthorized(), 0))
        assertFalse(RetryPolicy.shouldRetry(RequestClass.READ, RpiError.Forbidden("config"), 0))
    }
}

class CleartextPolicyTest {
    @Test fun privateHostsAllowed() {
        listOf("192.168.1.50", "10.0.0.5", "172.16.3.1", "127.0.0.1", "100.101.102.103", "rpicore-tail", "rpicore-tail.example.ts.net",
            "pi.local", "fd7a:115c:a1e0::9101:2ec9").forEach { assertTrue(it, CleartextPolicy.isPrivateHost(it)) }
    }
    @Test fun publicHostsRejectedOverHttp() {
        listOf("8.8.8.8", "example.com", "172.32.0.1", "100.128.0.1", "2001:4860::8888").forEach { assertFalse(it, CleartextPolicy.isPrivateHost(it)) }
        assertFalse(CleartextPolicy.isAllowed("http://example.com/".toHttpUrl()))
        assertTrue(CleartextPolicy.isAllowed("https://example.com/".toHttpUrl()))
    }
    @Test fun validateBaseNormalises() {
        assertEquals("http://192.168.1.50:8888/", CleartextPolicy.validateBase("192.168.1.50:8888").getOrThrow().toString())
        fun server(s: String) = CleartextPolicy.validateBase(s, CleartextPolicy.RPICORE_PORT).getOrThrow().toString()
        assertEquals("http://192.168.1.50:8888/", server("192.168.1.50"))
        assertEquals("http://rpicore-tail:8888/", server(" rpicore-tail/login "))
        assertEquals("http://192.168.1.50:9000/", server("192.168.1.50:9000"))
        assertEquals("https://pi.example.ts.net/", server("https://pi.example.ts.net"))
        assertEquals("http://192.168.1.60/", CleartextPolicy.validateBase("192.168.1.60").getOrThrow().toString())
        assertTrue(CleartextPolicy.validateBase("http://example.com:8888").isFailure)
        assertTrue(CleartextPolicy.validateBase("").isFailure)
    }
}

class WledAddressTest {
    private val url = "http://192.168.1.60"
    @Test fun ownAddressWins() {
        val s = cz.rpicore.app.core.data.AppSettings(wledServerUrl = url)
        assertEquals(url, s.wled); assertEquals("http://strip.local", s.copy(wledUrl = "http://strip.local").wled)
        assertEquals("", cz.rpicore.app.core.data.AppSettings().wled)
    }
    @Test fun followsTheServer() {
        val s = cz.rpicore.app.core.data.AppSettings(wledUrl = "$url/")          // what older versions stored
        assertEquals("", s.withServerWled(url).wledUrl)
        assertEquals("http://192.168.1.61", s.withServerWled(url).withServerWled("http://192.168.1.61").wled)
        assertEquals("$url/", s.withServerWled("http://192.168.1.61").wled)      // a different one was chosen on purpose
        assertEquals("$url/", s.withServerWled("").wled)
    }
}

class EndpointSelectorTest {
    private val local = "http://192.168.1.50:8888/".toHttpUrl()
    private val ts = "http://100.101.102.103:8888/".toHttpUrl()
    private fun state(active: EndpointId?, l: Health, t: Health, mode: EndpointMode = EndpointMode.AUTO) = EndpointState(
        mode = mode, configs = mapOf(EndpointId.LOCAL to EndpointConfig(EndpointId.LOCAL, local, true), EndpointId.TAILSCALE to EndpointConfig(EndpointId.TAILSCALE, ts, true)),
        health = mapOf(EndpointId.LOCAL to l, EndpointId.TAILSCALE to t), active = active)
    private fun ok(n: Int, since: Long) = Health(reachable = true, okStreak = n, okSinceMs = since)
    private val down = Health(reachable = false, failStreak = 2)

    @Test fun prefersLocal() = assertEquals(EndpointId.LOCAL, EndpointSelector.select(state(null, ok(1, 0), ok(1, 0)), 0))
    @Test fun fallsBackToTailscale() = assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(state(EndpointId.LOCAL, down, ok(1, 0)), 0))
    @Test fun singleFailureDoesNotLeave() {
        val l = EndpointSelector.recordProbe(ok(3, 0), false, null, "x", 1000)
        assertEquals(EndpointId.LOCAL, EndpointSelector.select(state(EndpointId.LOCAL, l, ok(1, 0)), 1000))
        val l2 = EndpointSelector.recordProbe(l, false, null, "x", 2000)
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(state(EndpointId.LOCAL, l2, ok(1, 0)), 2000))
    }
    @Test fun returnsHomeOnlyAfterStability() {
        val l = ok(2, 100_000)
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(state(EndpointId.TAILSCALE, l, ok(5, 0)), 105_000))
        assertEquals(EndpointId.LOCAL, EndpointSelector.select(state(EndpointId.TAILSCALE, l, ok(5, 0)), 100_000 + EndpointSelector.STABLE_MS))
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(state(EndpointId.TAILSCALE, ok(1, 0), ok(5, 0)), 1_000_000))
    }
    @Test fun forcedModes() {
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(state(null, ok(5, 0), down, EndpointMode.FORCE_TAILSCALE), 0))
        assertEquals(EndpointId.LOCAL, EndpointSelector.select(state(null, down, ok(5, 0), EndpointMode.FORCE_LOCAL), 0))
    }
    @Test fun offlineWhenNothingWorks() = assertNull(EndpointSelector.select(state(null, down, down), 0))

    // Hodinky: třetí cesta přes telefon
    private fun withPhone(active: EndpointId?, l: Health, t: Health, p: Health) = state(active, l, t).let { st ->
        st.copy(configs = st.configs + (EndpointId.PHONE to EndpointConfig(EndpointId.PHONE, EndpointManager.PHONE_BASE, true)),
            health = st.health + (EndpointId.PHONE to p))
    }
    @Test fun phoneIsLastResort() {
        assertEquals(EndpointId.PHONE, EndpointSelector.select(withPhone(null, down, down, ok(1, 0)), 0))
        assertEquals(EndpointId.LOCAL, EndpointSelector.select(withPhone(null, ok(1, 0), down, ok(1, 0)), 0))
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(withPhone(null, down, ok(1, 0), ok(1, 0)), 0))
    }
    @Test fun leavesPhoneWhenDirectIsStable() {
        assertEquals(EndpointId.PHONE, EndpointSelector.select(withPhone(EndpointId.PHONE, ok(1, 0), down, ok(5, 0)), 100_000))
        assertEquals(EndpointId.LOCAL, EndpointSelector.select(withPhone(EndpointId.PHONE, ok(2, 0), down, ok(5, 0)), EndpointSelector.STABLE_MS))
        assertEquals(EndpointId.TAILSCALE, EndpointSelector.select(withPhone(EndpointId.PHONE, down, ok(2, 0), ok(5, 0)), EndpointSelector.STABLE_MS))
    }
    @Test fun phoneBaseIsAllowedCleartext() = assertTrue(CleartextPolicy.isAllowed(EndpointManager.PHONE_BASE.resolve("/api/status")!!))
}

class NotificationPolicyTest {
    private var now = 1_000_000_000L
    private val p = NotificationPolicy { now }
    private val s = AppSettings(notificationsEnabled = true)
    private fun ev(key: String, cat: Category = Category.MOTION, important: Boolean = true, group: String? = "motion", ts: Long = now) =
        RpiEvent(key = key, type = "t", category = cat, important = important, title = "T", text = "", tsMs = ts, mergeGroup = group)

    @Test fun dedup() {
        assertTrue(p.decide(ev("a"), s) is Decision.Show)
        val d = p.decide(ev("a"), s)
        assertTrue(d is Decision.Suppress && !d.keepInHistory)
    }
    @Test fun oldEventsSuppressed() = assertTrue(p.decide(ev("old", ts = now - NotificationPolicy.MAX_AGE_MS - 1), s) is Decision.Suppress)
    @Test fun disabledGlobally() = assertTrue(p.decide(ev("x"), s.copy(notificationsEnabled = false)) is Decision.Suppress)
    @Test fun motionMergesWithinCooldown() {
        assertEquals(Decision.Show(1), p.decide(ev("m1"), s))
        now += 5_000
        assertEquals(Decision.Show(2), p.decide(ev("m2"), s))
        now += s.motionCooldownSec * 1000L
        assertEquals(Decision.Show(1), p.decide(ev("m3"), s))
    }
    @Test fun loadAlertCooldown() {
        assertTrue(p.decide(ev("l1", Category.LOAD, group = "load"), s) is Decision.Show)
        now += 60_000
        assertTrue(p.decide(ev("l2", Category.LOAD, group = "load"), s) is Decision.Suppress)
    }
    @Test fun categoryToggles() {
        assertFalse(NotificationPolicy.isEnabled(Category.MODULE_STATE, s))
        val on = s.copy(disabledCategories = NotificationPolicy.setEnabled(Category.MODULE_STATE, s, true))
        assertTrue(NotificationPolicy.isEnabled(Category.MODULE_STATE, on))
        val off = s.copy(disabledCategories = NotificationPolicy.setEnabled(Category.MOTION, s, false))
        assertTrue(p.decide(ev("z"), off) is Decision.Suppress)
    }
    @Test fun onlyImportantAndMutedModules() {
        assertTrue(p.decide(ev("i", important = false, group = null), s.copy(onlyImportant = true)) is Decision.Suppress)
        assertTrue(p.decide(RpiEvent("k", "t", Category.FEEDER, true, "T", "", module = "fishfeeder", tsMs = now), s.copy(mutedModules = setOf("fishfeeder"))) is Decision.Suppress)
    }
    @Test fun quietHoursWrapMidnight() {
        val c = java.util.Calendar.getInstance().apply { set(2026, 11, 3, 23, 30) }
        assertTrue(NotificationPolicy.inQuietHours(c.timeInMillis, 22 * 60, 7 * 60))
        c.set(java.util.Calendar.HOUR_OF_DAY, 12)
        assertFalse(NotificationPolicy.inQuietHours(c.timeInMillis, 22 * 60, 7 * 60))
    }
}
