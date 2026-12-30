package cz.rpicore.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.userMessage
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.i18n.Icon
import cz.rpicore.app.ui.i18n.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.UUID

/** Interkom: hlas z telefonu do reproduktoru u kamery. */

/**
 * Jedno zapnutí mikrofonu za druhým. [record] dává kousky zvuku, dokud neskončí, [send] je posílá serveru.
 * Každý požadavek vezme všechno, co se nahrálo, zatímco byl ten předchozí na cestě: na pomalé síti jde méně
 * větších kousků a hlas se nezpožďuje.
 */
class Talk(
    private val scope: CoroutineScope,
    private val send: suspend (id: String, sound: ByteArray, end: Boolean) -> Boolean,
    private val record: suspend (stopped: () -> Boolean, out: SendChannel<ByteArray>) -> Unit,
    private val onError: (Exception) -> Unit,
) {
    enum class State { OFF, CONNECTING, ON }
    private class Voice { @Volatile var stopped = false }

    var state by mutableStateOf(State.OFF); private set
    private var voice: Voice? = null
    private var job: Job? = null

    fun start() {
        if (voice != null) return
        val v = Voice()
        val before = job
        voice = v; state = State.CONNECTING
        job = scope.launch {
            try { speak(v, before) } catch (e: CancellationException) { throw e } catch (e: Exception) { onError(e) } finally { off(v) }
        }
    }

    /** Poslední slova ještě doběhnou na server. */
    fun stop() { voice?.let { it.stopped = true; off(it) } }

    private fun off(v: Voice) { if (voice === v) { voice = null; state = State.OFF } }

    private suspend fun speak(v: Voice, before: Job?) = coroutineScope {
        val sound = Channel<ByteArray>(MAX_WAITING, BufferOverflow.DROP_OLDEST)
        launch(Dispatchers.IO) { try { record({ v.stopped }, sound) } finally { sound.close() } }
        try {
            before?.join()                      // rychle znovu stisknuto: server musí nejdřív vědět, že ten předchozí skončil
            val id = UUID.randomUUID().toString()
            var sent = false
            for (piece in sound) {
                val ready = send(id, sound.rest(piece), false)
                sent = true
                if (ready && voice === v) state = State.ON
            }
            if (sent) send(id, ByteArray(0), true)
        } finally { v.stopped = true }          // po chybě nesmí mikrofon zůstat zapnutý
    }

    /** [first] a k němu všechno, co už čeká. */
    private fun ReceiveChannel<ByteArray>.rest(first: ByteArray): ByteArray {
        val all = mutableListOf(first)
        while (true) all += tryReceive().getOrNull() ?: break
        return ByteArray(all.sumOf { it.size }).also { out -> all.fold(0) { at, b -> b.copyInto(out, at); at + b.size } }
    }

    companion object {
        const val RATE = 16_000
        /** Kousek = 0,1 s (16 bitů na vzorek). */
        const val PIECE = RATE / 10 * 2
        /** Co se do 2 s nepodaří poslat, se zahodí: starý hlas už nikdo slyšet nechce. */
        private const val MAX_WAITING = 20
    }
}

/** Mikrofon telefonu po kouskách [Talk.PIECE]. Po konci ještě chvíli nahrává, ať se neusekne poslední slabika. */
@SuppressLint("MissingPermission")          // hlídá ho TalkButton
private fun recordVoice(stopped: () -> Boolean, out: SendChannel<ByteArray>) {
    val mono = AudioFormat.CHANNEL_IN_MONO; val pcm = AudioFormat.ENCODING_PCM_16BIT
    // VOICE_COMMUNICATION = telefon sám potlačí ozvěnu a šum jako při hovoru
    val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Talk.RATE, mono, pcm,
        maxOf(AudioRecord.getMinBufferSize(Talk.RATE, mono, pcm), 5 * Talk.PIECE))
    try {
        if (rec.state == AudioRecord.STATE_INITIALIZED) rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException(NO_MIC)
        var tail = 2
        while (!stopped() || tail-- > 0) {
            val b = ByteArray(Talk.PIECE)
            if (rec.read(b, 0, b.size) != b.size) throw IOException(NO_MIC)
            out.trySend(b)
        }
    } finally { rec.release() }
}

private const val NO_MIC = "Mikrofon se nepodařilo zapnout"
/** Kratší stisk je klepnutí: mikrofon zůstane zapnutý do dalšího. */
private const val HOLD_MS = 400L
/** Takhle dlouho se čeká, jestli prst na tlačítku jen neposouvá stránku. */
private const val PRESS_MS = 120L

@Composable
fun rememberTalk(actions: Actions): Talk {
    val g = LocalGraph.current
    val scope = rememberAppScope()
    val talk = remember { Talk(scope, g.api::talk, ::recordVoice) { actions.toast(it.userMessage()) } }
    // mimo obrazovku kamery ani na pozadí mikrofon neběží
    OnDispose { talk.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { talk.stop() }
    return talk
}

/** Podržením se mluví, dokud je prst na tlačítku; klepnutím do dalšího klepnutí. */
@Composable
fun TalkButton(talk: Talk, actions: Actions) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        actions.toast(if (ok) "Mikrofon je povolený, teď můžeš mluvit" else "Aplikace nemá povolený mikrofon. Povol ho v nastavení telefonu.")
    }
    fun start() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) talk.start()
        else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
    var held by remember { mutableStateOf(false) }
    val on = talk.state != Talk.State.OFF
    LaunchedEffect(talk.state) { if (talk.state == Talk.State.ON) haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    // onClick volá jen klávesnice a čtečka obrazovky, dotyk si bere pointerInput
    Button(onClick = { if (on) talk.stop() else start() },
        colors = if (on) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
        modifier = Modifier.fillMaxWidth().pointerInput(talk) {
            awaitEachGesture {
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                val tapped = withTimeoutOrNull(PRESS_MS) { up(down, mayScroll = true) }
                if (tapped == false) return@awaitEachGesture
                val wasOn = talk.state != Talk.State.OFF
                if (wasOn) talk.stop() else start()
                if (tapped == null) {
                    held = !wasOn
                    try { up(down, mayScroll = false) } finally { held = false }
                    if (!wasOn && SystemClock.uptimeMillis() - down.uptimeMillis >= HOLD_MS) talk.stop()
                }
            }
        }) {
        Icon(if (on && !held) Icons.Default.Stop else Icons.Default.Mic, null); Gap()
        Text(when {
            !on -> "Mluvit"
            talk.state == Talk.State.CONNECTING -> "Připojuji…"
            held -> "Mluvíš…"
            else -> "Přestat mluvit"
        })
    }
    Text("Podrž a mluv, nebo klepni a mluv do dalšího klepnutí", Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Čeká na zvednutí prstu [down]. False = prst posouvá stránku, dotyk je její. */
private suspend fun AwaitPointerEventScope.up(down: PointerInputChange, mayScroll: Boolean): Boolean {
    while (true) {
        val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return true
        if (mayScroll && c.pressed && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return false
        if (!mayScroll || !c.pressed) c.consume()
        if (!c.pressed) return true
    }
}

/** Kudy hraje hlas z interkomu. S výstupem hudby v Médiích nemá nic společného. */
@Composable
fun SpeakerChoice(actions: Actions) {
    val g = LocalGraph.current
    val load = rememberLoad("speakers") { g.api.speakers().obj ?: JsonObject(emptyMap()) }
    val d = load.data
    if (d == null) { load.error?.let { Note(it, NoteKind.ERR) }; return }
    val device = remember { Saved(d["device"].str.orEmpty()) }
    Choice("Reproduktor pro interkom", speakerOptions(d), device.value) { v ->
        actions.save(device, v) { g.api.setConfig("camera", mapOf("intercom.device" to it)) }
    }
    Text("Hraje z něj hlas po stisku Mluvit. Výstup hudby se tím nemění. Nový Bluetooth reproduktor spáruješ v Médiích, modul Média k tomu musí běžet.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Only(Perm.TALK, "modules:camera") {
        OutlinedButton(enabled = !actions.isBusy("speaker"), onClick = {
            actions.run("speaker", refresh = false, onDone = { actions.toast("Zahráno: ${raw((it as? kotlinx.serialization.json.JsonElement).str)}") }) { g.api.testSpeaker() }
        }) { Icon(Icons.Default.VolumeUp, null); Gap(); Text("Vyzkoušet") }
    }
}

/** Odpověď `camera.speakers` → co nabídnout; prázdné id = vybrat automaticky. */
internal fun speakerOptions(d: JsonObject): List<Pair<String, String>> {
    val auto = d["automatic"].str
    return listOf("" to if (auto.isNullOrEmpty()) "Automaticky (nic není připojené)" else "Automaticky (${raw(auto)})") +
        d["speakers"].objects().map { s ->
            s["id"].str.orEmpty() to raw(s["name"].str) + (mapOf("bluetooth" to " · Bluetooth", "usb" to " · USB")[s["kind"].str] ?: "") +
                if (s["connected"].bool == false) " · nepřipojeno" else ""
        }
}
