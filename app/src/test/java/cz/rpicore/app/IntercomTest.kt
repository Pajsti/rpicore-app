package cz.rpicore.app

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.ui.screens.Talk
import cz.rpicore.app.ui.screens.speakerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.SendChannel
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Collections

class IntercomTest {
    private class Sent(val id: String, val sound: ByteArray, val end: Boolean)
    private val sent: MutableList<Sent> = Collections.synchronizedList(mutableListOf())
    private val errors: MutableList<Exception> = Collections.synchronizedList(mutableListOf())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var recording = 0
    @After fun end() { scope.cancel(); I18n.lang = "cs" }

    /** Mikrofon: každých 10 ms kousek s dalším číslem, dokud ho nikdo nevypne. */
    private val mic: suspend (() -> Boolean, SendChannel<ByteArray>) -> Unit = { stopped, out ->
        recording++
        try { var n = 0; while (!stopped()) { out.trySend(byteArrayOf(n.toByte(), n.toByte())); n++; Thread.sleep(10) } } finally { recording-- }
    }
    private fun talk(answerMs: Long, ready: (Int) -> Boolean = { true }) = Talk(scope, { id, sound, end ->
        delay(answerMs); sent += Sent(id, sound, end); ready(sent.size)
    }, mic) { errors += it }
    private fun until(what: String, ms: Long = 3_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { assertTrue("nedočkal jsem se: $what", System.currentTimeMillis() < end); Thread.sleep(5) }
    }

    @Test fun slowNetworkGetsFewerBiggerPieces() {
        val t = talk(100, ready = { it >= 3 })
        t.start(); t.start()                                    // druhý stisk během mluvení nic nezapne
        assertEquals(Talk.State.CONNECTING, t.state)
        until("reproduktor hraje") { t.state == Talk.State.ON }
        Thread.sleep(300); t.stop()
        assertEquals(Talk.State.OFF, t.state)
        until("konec") { sent.lastOrNull()?.end == true }
        assertEquals(1, sent.map { it.id }.distinct().size); assertEquals(1, sent.count { it.end })
        assertTrue(sent.last().id.matches(Regex("[\\w-]{8,64}")))
        val all = sent.flatMap { it.sound.toList() }.map { it.toInt() and 255 }
        assertEquals((0 until all.size / 2).flatMap { listOf(it, it) }, all)       // nic nechybí a je to popořadě
        assertTrue("${all.size / 2} kousků v ${sent.size} požadavcích", all.size / 2 > 3 * sent.size)
        assertEquals(0, recording); assertTrue(errors.isEmpty())
    }

    @Test fun oldSoundIsDroppedWhenTheNetworkHangs() {
        val t = talk(700)
        t.start(); Thread.sleep(900); t.stop(); until("konec") { sent.lastOrNull()?.end == true }
        assertTrue("${sent.map { it.sound.size / 2 }}", sent.all { it.sound.size / 2 <= 21 })
        // zůstalo to nejnovější
        assertTrue(sent[1].sound.last().toInt() > 60)
    }

    @Test fun pressedAgainAtOnceWaitsForTheEndOfTheLastOne() {
        val t = talk(80)
        t.start(); Thread.sleep(150); t.stop(); t.start(); Thread.sleep(150); t.stop()
        until("dva konce") { sent.count { it.end } == 2 }
        val ids = sent.map { it.id }
        assertEquals(2, ids.distinct().size)
        assertEquals("hlasy se nesmí míchat", ids, ids.sortedBy { ids.indexOf(it) })
        assertTrue(sent[ids.lastIndexOf(ids[0])].end)
    }

    @Test fun errorTurnsTheMicrophoneOff() {
        val t = Talk(scope, { _, _, _ -> throw IOException("Žádný reproduktor není připojený") }, mic) { errors += it }
        t.start()
        until("chyba") { errors.isNotEmpty() && t.state == Talk.State.OFF && recording == 0 }
        assertEquals(listOf("Žádný reproduktor není připojený"), errors.map { it.message })
        // a jde to zkusit znovu
        t.start(); until("druhá chyba") { errors.size == 2 && recording == 0 }
    }

    @Test fun microphoneThatCantStartIsReported() {
        val t = Talk(scope, { _, _, _ -> true }, { _, _ -> throw IOException("Mikrofon se nepodařilo zapnout") }) { errors += it }
        t.start(); until("chyba") { errors.isNotEmpty() && t.state == Talk.State.OFF }
        assertEquals("Mikrofon se nepodařilo zapnout", errors.single().message)
    }

    @Test fun speakersAreOfferedByNameAndNamesAreNotTranslated() {
        fun of(json: String) = speakerOptions(RpiJson.parseToJsonElement(json).jsonObject).map { (id, label) -> id to I18n.tr(label) }
        val two = """{"device":"","automatic":"Kuchyně","speakers":[
            {"id":"bt.1","name":"Kuchyně","kind":"bluetooth","connected":true},{"id":"usb.1","name":"USB DAC","kind":"usb","connected":false},
            {"id":"jack","name":"Sluchátka","kind":"jack","connected":true}]}"""
        assertEquals(listOf("" to "Automaticky (Kuchyně)", "bt.1" to "Kuchyně · Bluetooth", "usb.1" to "USB DAC · USB · nepřipojeno", "jack" to "Sluchátka"), of(two))
        assertEquals(listOf("" to "Automaticky (nic není připojené)"), of("""{"device":"","automatic":"","speakers":[]}"""))
        I18n.lang = "en"
        assertEquals(listOf("" to "Automatic (Kuchyně)", "bt.1" to "Kuchyně · Bluetooth", "usb.1" to "USB DAC · USB · not connected", "jack" to "Sluchátka"), of(two))
        assertEquals(listOf("" to "Automatic (nothing is connected)"), of("""{"device":"","automatic":"","speakers":[]}"""))
    }
}
