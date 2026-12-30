package cz.rpicore.app

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Role
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.ui.screens.Access
import cz.rpicore.app.ui.screens.Edited
import cz.rpicore.app.ui.screens.rightsText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Role a oprávnění: stejná pravidla jako `webui/rights.py` na serveru. */
class AccessTest {
    private fun status(perms: String, role: String? = "custom") =
        Status.parse(RpiJson.parseToJsonElement("""{"perms":[$perms]${role?.let { ""","role":"$it"""" }.orEmpty()}}"""))

    private val access = Access.parse(RpiJson.parseToJsonElement("""{"ok":true,"has_admin":true,
        "entries":[{"ip":"192.168.1.5","role":"admin","label":"Mobil","last_seen":"2026-12-30T10:00:00","count":5,"perms":["feeder"]},
                   {"ip":"192.168.1.6","role":"custom","label":"","count":1,"perms":["config:camera"]},
                   {"ip":"192.168.1.7","role":"read"}],
        "roles":{"admin":{"perms":["read","config","modules","admin"],"changed":false},"read":{"perms":["read","view_stream"],"changed":true},
                 "editor":{"perms":["read","config"],"changed":false},"default":{"perms":["feeder"],"changed":false}},
        "meta":{"mode":"acl","default_role":"read"},
        "scopes":{"camera":["read","config","modules"],"media":["read","config","modules"],"storage":["read","modules"]}}""").obj!!)!!

    @Test fun rightForOneModuleAndRightsInsideOthers() {
        assertTrue(Perm.allows(listOf("config:camera"), "config:camera"))
        assertTrue(Perm.allows(listOf("config:camera"), "read:camera"))
        assertFalse(Perm.allows(listOf("config:camera"), "config:media"))
        assertFalse(Perm.allows(listOf("config:camera"), "config"))
        assertTrue(Perm.allows(listOf("config"), "config:media"))
        assertTrue(Perm.allows(listOf("console"), Perm.SYSTEM))
        assertFalse(Perm.allows(listOf("system", "logs"), Perm.CONSOLE))
        assertEquals("Měnit nastavení", Perm.label("config:camera"))
    }

    @Test fun statusSaysWhatTheDeviceMayDo() {
        val s = status(""""view_stream","config:media"""")
        assertEquals(Role.CUSTOM, s.role)
        assertTrue(s.can("modules:media", "read:media"))
        assertFalse(s.can("modules:media"))
        assertTrue(s.can(null))
        assertEquals(listOf(true, true, false), listOf("camera", "media", "storage").map(s::sees))
        assertFalse(status(""""config"""").can(Perm.ADMIN))
        // starší server role nemá a kdo měnil nastavení, spravoval i přístup
        assertTrue(status(""""config"""", role = null).can(Perm.ADMIN))
        assertNull(status(""""config"""", role = null).role)
    }

    @Test fun readsTheServersAnswer() {
        assertEquals(listOf("acl", Role.READ, setOf(Role.READ)), listOf(access.mode, access.newRole, access.changed))
        assertEquals(listOf(Role.ADMIN, Role.CUSTOM, Role.READ), access.devices.map { it.role })
        assertEquals(listOf("config:camera"), access.rights(access.devices[1]))
        assertEquals(listOf("read", "view_stream"), access.rights(null))         // nové zařízení
        assertNull(Access.parse(RpiJson.parseToJsonElement("""{"entries":[],"meta":{}}""").obj!!))
    }

    @Test fun boxesOfRightsInsideOthersCantBeCleared() {
        val on = Access.Box(on = true, fixed = false)
        val part = Access.Box(on = true, fixed = true)
        assertEquals(Access.Box(on = false, fixed = false), access.box(listOf("read"), "config"))
        assertEquals(on, access.box(listOf("config"), "config:media"))           // jeden modul jde z celku vyjmout
        assertEquals(part, access.box(listOf("config"), "read"))
        assertEquals(part, access.box(listOf("config:camera"), "read:camera"))
        assertEquals(Access.Box(on = false, fixed = false), access.box(listOf("config:camera"), "read"))
        assertEquals(part, access.box(listOf("admin"), "admin", Role.ADMIN))
        assertEquals(on, access.box(listOf("admin"), "admin", Role.EDITOR))
    }

    @Test fun rightForAllModulesAndForOne() {
        assertEquals(listOf("read", "config:camera"), access.with(listOf("read"), "config:camera", true))
        assertEquals(listOf("read", "config"), access.with(listOf("read", "config:camera"), "config", true))
        assertEquals(listOf("read"), access.with(listOf("read", "config:camera"), "config:camera", false))
        // z „všechny“ zbudou ostatní moduly, kterým to oprávnění jde dát zvlášť
        assertEquals(listOf("view_stream", "config:media"), access.with(listOf("config", "view_stream"), "config:camera", false))
        assertEquals(listOf("modules:camera", "modules:storage"), access.with(listOf("modules"), "modules:media", false))
    }

    @Test fun warnsBeforeLockingItselfOut() {
        val me = access.devices[0]
        assertTrue(access.opens(me.ip))
        assertFalse(access.opens("192.168.1.7"))
        assertFalse(access.opens("192.168.1.99"))
        val second = access.copy(devices = access.devices + me.copy(ip = "192.168.1.8"))
        assertFalse(second.copy(devices = second.devices.map { if (it == me) it.copy(role = Role.EDITOR) else it }).opens(me.ip))
        assertFalse(second.copy(devices = second.devices - me).opens(me.ip))
        // bez jediného admina a v režimu jen s heslem smí každý přihlášený všechno
        assertTrue(access.copy(devices = access.devices - me).opens("192.168.1.7"))
        assertTrue(access.copy(mode = "login_only").opens("192.168.1.7"))
        assertTrue(access.copy(roles = access.roles + (Role.READ to listOf("admin"))).opens("192.168.1.7"))
    }

    /** Zaškrtnutí rychle za sebou se nesmí ztratit, ani když mezitím přijde starší stav ze serveru. */
    @Test fun quickChangesDontDisappear() = runBlocking {
        var answer = CompletableDeferred<String>()
        val e = Edited("") { answer.await() }
        e.change("role", "a")
        val first = launch(start = CoroutineStart.UNDISPATCHED) { e.done("role", ok = true) }     // server ještě neodpověděl
        e.change("device", "ab")
        answer.complete("a"); first.join()
        assertEquals("ab", e.value)
        e.change("role", "abc")
        e.done("device", ok = true)                                                                 // druhá se ještě ukládá
        assertEquals("abc", e.value)
        answer = CompletableDeferred("abc")
        e.done("role", ok = true)
        assertEquals("abc", e.value)
        // co server nepřijme, to se vrátí
        e.change("role", "abcd")
        answer = CompletableDeferred<String>().apply { completeExceptionally(java.io.IOException("offline")) }
        e.done("role", ok = false)
        assertEquals("abc", e.value)
    }

    @Test fun rightsInWords() {
        assertEquals("Vidět stav a nastavení, Měnit nastavení (Kamera, Média), Krmítko",
            I18n.plain(rightsText(listOf("feeder", "config:media", "read", "config:camera"))))
        assertEquals("", rightsText(emptyList()))
    }
}
