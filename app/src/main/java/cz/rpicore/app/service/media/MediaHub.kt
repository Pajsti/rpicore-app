package cz.rpicore.app.service.media

import android.content.ComponentName
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import cz.rpicore.app.AppGraph
import cz.rpicore.app.core.data.VolumeTarget
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.model.MediaState
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.Redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Efektivní cíl hlasitosti po vyhodnocení AUTO. */
enum class VolumeSink { PLAYER, BT_SPEAKER }

data class MediaUi(
    val media: MediaState?,
    val volume: Int?,
    val sink: VolumeSink,
    val btAvailable: Boolean,
    val mixerMissing: Boolean,
    val album: String?,
    val repeat: Boolean?,
    val random: Boolean?,
)

/**
 * Sdílený stav a ovládání přehrávání pro UI i MediaSession (jeden zdroj pravdy, žádné dvojí pollování).
 * Rozhoduje, kdy má běžet [RpicoreMediaService] (ARCHITECTURE §7.4): při `play`/`pause`, po pauze ještě
 * „grace“ minut, po `stop`/`offline` se session uvolní.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class MediaHub(private val ctx: Context, val g: AppGraph) {
    /** S-2 (`GET /api/media/cover`) – null = neověřeno, false = server ho nemá (404). */
    @Volatile var coverSupported: Boolean? = null
        private set

    private fun detectCover() {
        if (coverSupported != null) return
        coverSupported = false
        g.scope.launch {
            coverSupported = try { g.client.bytes("/api/media/cover?file="); true }
            catch (e: cz.rpicore.app.core.net.RpiError.NotFound) { false }
            catch (e: cz.rpicore.app.core.net.RpiError.Module) { true }
            catch (e: Exception) { null }
        }
    }

    private val _ui = MutableStateFlow(MediaUi(null, null, VolumeSink.PLAYER, false, false, null, null, null))
    val ui: StateFlow<MediaUi> = _ui.asStateFlow()

    /** Optimistický stav po akci (jako WebUI) – platí do dalšího statusu nebo [OPTIMISTIC_MS]. */
    private var optimisticState: Pair<String, Long>? = null

    val volume = VolumeController(g.scope) { v -> sendVolume(v) }

    private var btAvailable = false
    private var btVolume: Int? = null
    private var extraForFile: String? = null
    private var extra: Triple<String?, Boolean?, Boolean?> = Triple(null, null, null)
    private var controller: MediaController? = null
    private var connecting = false
    private var releaseJob: Job? = null
    private var btJob: Job? = null

    fun start() {
        g.scope.launch {
            combine(g.server.status, volume.volume, g.settings.flow) { s, _, st -> Triple(s, st, s?.media) }.collect { (s, st, m) ->
                val media = m?.let { mm -> optimisticState?.takeIf { System.currentTimeMillis() - it.second < OPTIMISTIC_MS }?.let { mm.copy(state = it.first) } ?: mm }
                if (m != null && optimisticState != null && m.state == optimisticState!!.first) optimisticState = null
                val sink = effectiveSink(st.volumeTarget)
                val serverVol = if (sink == VolumeSink.BT_SPEAKER) btVolume else m?.volume
                val shown = volume.onServerValue(serverVol)
                maybeLoadExtra(m)
                if (m != null && !m.isExternal && m.active) detectCover()
                _ui.value = if (m?.spotifyControl == true)
                    MediaUi(media, shown, sink, btAvailable, false, m.album, m.repeatMode.let { it != null && it != "off" }, m.shuffle == true)
                else MediaUi(media, shown, sink, btAvailable, sink == VolumeSink.PLAYER && (m?.volume ?: 0) < 0,
                    m?.album ?: extra.first, m?.repeat ?: extra.second, m?.random ?: extra.third)
                manageSession(media, st.mediaSessionEnabled && s?.can("modules:media") == true &&
                    (st.mediaSessionSpotify || m?.isSpotify != true), st.mediaGraceMin)
            }
        }
        // Změna cíle hlasitosti → reset lokální hodnoty.
        g.scope.launch {
            g.settings.flow.map { it.volumeTarget }.distinctUntilChanged().collect {
                volume.reset(if (effectiveSink(it) == VolumeSink.BT_SPEAKER) btVolume else g.server.status.value?.media?.volume)
                volume.debounceMs = if (effectiveSink(it) == VolumeSink.BT_SPEAKER) 400 else 120
            }
        }
    }

    private fun effectiveSink(t: VolumeTarget) = when (t) {
        VolumeTarget.PLAYER -> VolumeSink.PLAYER
        VolumeTarget.BT_SPEAKER -> VolumeSink.BT_SPEAKER
        VolumeTarget.AUTO -> if (btAvailable) VolumeSink.BT_SPEAKER else VolumeSink.PLAYER
    }

    private suspend fun sendVolume(v: Int) {
        if (effectiveSink(g.settings.current.volumeTarget) == VolumeSink.BT_SPEAKER) { g.api.btSetVolume(v); btVolume = v }
        else g.api.setVolume(v)
    }

    /** Album/repeat/random pro MPD (bez S-3 nejsou ve `status.media`) – jen při změně skladby. */
    private fun maybeLoadExtra(m: MediaState?) {
        if (m == null || m.isExternal || !m.active || m.album != null) return
        val key = "${m.title}|${m.artist}|${m.pos}"
        if (key == extraForFile) return
        extraForFile = key
        g.scope.launch {
            runCatching {
                val song = g.api.currentSong()
                val st = g.api.playbackStatus()
                extra = Triple(song["album"].str?.takeIf { it.isNotBlank() }, st["repeat"].bool, st["random"].bool)
                g.server.status.value?.let { _ui.value = _ui.value.copy(album = extra.first ?: _ui.value.album, repeat = extra.second, random = extra.third) }
            }
        }
    }

    /** Zjištění BT reproduktoru (AUTO/BT cíl) – pomalé volání (wpctl), proto zřídka. */
    private fun ensureBtPolling(active: Boolean) {
        val target = g.settings.current.volumeTarget
        val need = active && target != VolumeTarget.PLAYER
        if (!need) { btJob?.cancel(); btJob = null; return }
        if (btJob?.isActive == true) return
        btJob = g.scope.launch {
            while (true) {
                try {
                    val r = g.api.btGetVolume()
                    btAvailable = r["available"].bool == true
                    btVolume = r["volume"].int
                    if (effectiveSink(g.settings.current.volumeTarget) == VolumeSink.BT_SPEAKER) volume.onServerValue(btVolume)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                delay(20_000)
            }
        }
    }

    // ---------------------------------------------------------------- ovládání (UI i session)

    private val cur get() = g.server.status.value?.media
    /** Spotify přes Soloist: příkazy jdou do `media.spotify_control`, ne do MPD. */
    private val spotify get() = cur?.spotifyControl == true

    suspend fun playPause() {
        val m = g.server.status.value?.media ?: return
        if (m.spotifyControl) { optimistic(if (m.playing) "pause" else "play"); g.api.playPauseFor(m) }
        else if (m.playing) { optimistic("pause"); g.api.pauseToggle() }
        else if (m.state == "pause") { optimistic("play"); g.api.pauseToggle() } // pause = toggle → pokračuje (`pause 0`)
        else { optimistic("play"); g.api.play() }
        g.server.refreshSoon()
    }

    suspend fun play() { val m = g.server.status.value?.media; if (m?.playing != true) playPause() }
    suspend fun pause() { val m = g.server.status.value?.media; if (m?.playing == true) playPause() }
    suspend fun next() { g.api.nextFor(cur); g.server.refreshSoon() }
    suspend fun prev() { g.api.prevFor(cur); g.server.refreshSoon() }
    suspend fun stop() { val m = cur; optimistic(if (m?.spotifyControl == true) "pause" else "stop"); g.api.stopFor(m); g.server.refreshSoon() }
    suspend fun seek(sec: Double) { if (spotify) g.api.spotify("seek", sec) else g.api.seek(sec); g.server.refreshSoon() }
    suspend fun setRandom(on: Boolean) {
        if (spotify) { g.api.spotify("shuffle", on); _ui.value = _ui.value.copy(random = on); g.server.refreshSoon(); return }
        g.api.setRandom(on); extra = extra.copy(third = on); _ui.value = _ui.value.copy(random = on)
    }
    suspend fun setRepeat(on: Boolean) {
        if (spotify) { setSpotifyRepeat(if (on) "context" else "off"); return }
        g.api.setRepeat(on); extra = extra.copy(second = on); _ui.value = _ui.value.copy(repeat = on)
    }
    /** Spotify: off | context (playlist/album) | track. */
    suspend fun setSpotifyRepeat(mode: String) { g.api.spotify("repeat", mode); _ui.value = _ui.value.copy(repeat = mode != "off"); g.server.refreshSoon() }
    /** Hlasitost Soloistu (vlastní softwarová, nezávislá na hlasitosti DACu). */
    suspend fun setSpotifyVolume(v: Int) { g.api.spotify("volume", v.coerceIn(0, 100)); g.server.refreshSoon() }

    private fun optimistic(state: String) { optimisticState = state to System.currentTimeMillis() }

    // ---------------------------------------------------------------- životní cyklus session

    private fun manageSession(m: MediaState?, enabled: Boolean, graceMin: Int) {
        val active = enabled && m != null && m.active
        ensureBtPolling(active)
        val running = controller != null || connecting || RpicoreMediaService.instance != null
        if (active && m!!.playing) { graceOver = false; cancelRelease(); connect() }
        else if (active) { // pauza → session zůstává po dobu grace, pak se schová až do dalšího přehrávání
            if (releaseShort) cancelRelease()
            val show = !graceOver && appVisible()   // pauzu starší než tenhle proces ukázat jen v otevřené aplikaci
            if (show) connect()
            if (releaseJob == null && (show || running))
                releaseJob = g.scope.launch { delay(graceMin * 60_000L); graceOver = true; disconnect() }
        } else {
            graceOver = false
            // i služba spuštěná systémem / hodinkami (ne přes connect()) musí při neaktivní session skončit
            if (running && (releaseJob == null || !releaseShort)) {
                cancelRelease(); releaseShort = true
                releaseJob = g.scope.launch { delay(if (enabled) 3_000 else 0); disconnect() }
            }
        }
    }

    /** Pozastavený přehrávač se už po nastavené době schoval. */
    @Volatile private var graceOver = false
    private fun appVisible() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private var releaseShort = false
    private fun cancelRelease() { releaseJob?.cancel(); releaseJob = null; releaseShort = false }

    private fun connect() {
        if (controller != null || connecting) return
        connecting = true
        g.scope.launch(Dispatchers.Main) {
            try {
                val token = SessionToken(ctx, ComponentName(ctx, RpicoreMediaService::class.java))
                val f = MediaController.Builder(ctx, token).buildAsync()
                f.addListener({ runCatching { controller = f.get() }.onFailure { Redact.w("MediaHub", "connect", it) }; connecting = false }, MoreExecutors.directExecutor())
            } catch (e: Exception) { connecting = false; Redact.w("MediaHub", "connect", e) }
        }
    }

    private suspend fun disconnect() {
        releaseJob = null
        withContext(Dispatchers.Main) {
            controller?.release(); controller = null
            RpicoreMediaService.instance?.shutdown()
        }
    }

    companion object { const val OPTIMISTIC_MS = 4_000L }
}
