package cz.rpicore.app

import cz.rpicore.app.core.net.Relay
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayTest {
    @Test fun requestRoundTrip() {
        val body = byteArrayOf(0, 10, 13, 255.toByte(), 65) // binární tělo i s \n
        val r = Relay.decodeReq(Relay.encode(Relay.Req("POST", "/api/call?x=1", "application/json", body, 7000)))
        assertEquals("POST", r.method); assertEquals("/api/call?x=1", r.path); assertEquals("application/json", r.contentType)
        assertArrayEquals(body, r.body); assertEquals(7000L, r.timeoutMs)
    }

    @Test fun requestWithoutBody() {
        val r = Relay.decodeReq(Relay.encode(Relay.Req("GET", "/api/status", null, null, null)))
        assertNull(r.body); assertNull(r.contentType); assertNull(r.timeoutMs)
    }

    @Test fun responseRoundTrip() {
        val img = ByteArray(5000) { (it * 7).toByte() }
        val r = Relay.decodeResp(Relay.encode(Relay.Resp(200, "image/jpeg", img)))
        assertEquals(200, r.code); assertEquals("image/jpeg", r.contentType); assertArrayEquals(img, r.body)
        val e = Relay.decodeResp(Relay.encode(Relay.Resp(Relay.CODE_MAYBE_SENT, null, ByteArray(0), "x")))
        assertEquals(Relay.CODE_MAYBE_SENT, e.code); assertEquals("x", e.error)
    }

    @Test fun garbageIsUnreachable() {
        assertEquals(Relay.CODE_UNREACHABLE, Relay.decodeResp("nonsense".toByteArray()).code)
    }

    @Test fun pingKeepsPasswordOnlyWhenSent() {
        val p = Relay.Ping(true, "Lokální", "http://192.168.1.10:8888", "", true, false, "http://192.168.1.60", null)
        assertEquals(p, Relay.decodePing(Relay.encode(p)))
        assertEquals("s", Relay.decodePing(Relay.encode(p.copy(password = "s"))).password)
    }

    @Test fun allowedPaths() {
        assertTrue(Relay.allowed("GET", "/api/status"))
        assertTrue(Relay.allowed("POST", "/api/call"))
        assertTrue(Relay.allowed("GET", "/rpicore/snapshot"))
        assertTrue(Relay.allowed("GET", "/manifest.webmanifest"))
        assertFalse(Relay.allowed("POST", "/api/shell"))
        assertFalse(Relay.allowed("POST", "/api/password"))
        assertFalse(Relay.allowed("POST", "/api/acl/add"))
        assertFalse(Relay.allowed("POST", "/api/files/delete"))
        assertFalse(Relay.allowed("GET", "/rpicore/videostream/mjpeg"))
        assertFalse(Relay.allowed("GET", "/etc/passwd"))
        assertFalse(Relay.allowed("POST", "/rpicore/snapshot"))
    }

    @Test fun wledPaths() {
        assertTrue(Relay.wledAllowed("/json/state")); assertTrue(Relay.wledAllowed("/json/si")); assertTrue(Relay.wledAllowed("/presets.json"))
        assertFalse(Relay.wledAllowed("/reset")); assertFalse(Relay.wledAllowed("/json/../reset")); assertFalse(Relay.wledAllowed("/presetsXjson"))
        assertFalse(Relay.wledAllowed("/update"))
    }
}
