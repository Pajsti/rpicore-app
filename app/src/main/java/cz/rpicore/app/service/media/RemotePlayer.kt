package cz.rpicore.app.service.media

import android.net.Uri
import android.os.Looper
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import cz.rpicore.app.core.net.Redact
import cz.rpicore.app.core.net.RequestClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * „Průhledné zrcadlo“ vzdáleného přehrávání (ARCHITECTURE §7.1): nehraje zvuk, jen zobrazuje stav MPD/Spotify
 * a převádí příkazy systému (notifikace, zamykací obrazovka, BT/headset tlačítka, **hardwarová hlasitost**) na API.
 * `DeviceInfo(PLAYBACK_TYPE_REMOTE, 0..N)` → Media3 nastaví `setPlaybackToRemote(VolumeProvider)` a systém
 * posílá VOL± sem (ověřeno Spikem A na One UI 8).
 *
 * Stupnice je v **krocích appky** ([VolumeSteps]), ne 0..100: Android po stisku hned ukáže „optimistickou“
 * hodnotu +1 dílek a skutečnou hodnotu až ~1 s po posledním stisku. Při 0..100 to vypadalo jako malinkatý
 * krůček a pak skok o 20 %; s dílkem = krok se panel hne hned o správnou hodnotu.
 */
@UnstableApi
class RemotePlayer(
    looper: Looper,
    private val hub: MediaHub,
    private val scope: CoroutineScope,
    private val step: () -> Int,
    private val artworkFor: (MediaMetadata.Builder, cz.rpicore.app.core.model.MediaState) -> Unit,
) : SimpleBasePlayer(looper) {

    fun refresh() = invalidateState()

    override fun getState(): State {
        val ui = hub.ui.value
        val m = ui.media
        val steps = VolumeSteps(step())
        val device = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(steps.levels).build()
        val vol = steps.toLevel(currentPercent())
        val volCmds = Player.Commands.Builder().addAll(
            COMMAND_GET_DEVICE_VOLUME, COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        )
        if (m == null || !m.active) {
            return State.Builder()
                .setAvailableCommands(volCmds.add(COMMAND_GET_TIMELINE).build())
                .setPlaybackState(STATE_IDLE)
                .setDeviceInfo(device).setDeviceVolume(vol)
                .build()
        }
        val external = !m.controllable   // librespot / telefon přes Bluetooth → jen zobrazení (ARCHITECTURE §7.2)
        val sp = m.spotifyControl        // Spotify Soloist → ovládá se přes media.spotify_control
        val cmds = volCmds.addAll(COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_METADATA, COMMAND_GET_TIMELINE)
        if (!external) {
            cmds.addAll(COMMAND_PLAY_PAUSE, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, COMMAND_SEEK_TO_MEDIA_ITEM,
                COMMAND_SET_SHUFFLE_MODE, COMMAND_SET_REPEAT_MODE)
            if (!sp) cmds.add(COMMAND_STOP)
            if (m.seekable) cmds.add(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        }
        val md = MediaMetadata.Builder()
            .setTitle(m.title.ifBlank { cz.rpicore.app.core.i18n.I18n.tr(if (m.radio) "Rádio" else "Neznámá skladba") })
            .setArtist(m.artist.ifBlank { null })
            .setAlbumTitle(ui.album)
            .setStation(if (m.radio) m.title else null)
            .setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(if (m.radio) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_MUSIC)
            .apply { artworkFor(this, m) }
            .build()
        val durUs = m.duration?.takeIf { it > 0 && !m.radio }?.let { (it * 1_000_000).toLong() } ?: C_TIME_UNSET
        val current = MediaItemData.Builder("cur:${m.source}:${m.pos}:${m.title}:${m.artist}")
            .setMediaMetadata(md).setDurationUs(durUs).setIsSeekable(durUs != C_TIME_UNSET && m.seekable)
            .setIsDynamic(m.radio).build()

        // Fronta MPD jako playlist → systém ví, zda existuje další/předchozí, a „Další“ = queue_play(pos+1).
        // Spotify: [předchozí, aktuální, další] – frontu zná jen Spotify, takže další/předchozí jsou vždy k dispozici.
        val w = queueWindow(m)
        shown = w
        val playlist = List(w.size) { i -> if (i == w.index) current else MediaItemData.Builder("q${w.start + i}").build() }

        val posMs = ((m.elapsedAt(System.currentTimeMillis()) ?: 0.0) * 1000).toLong()
        return State.Builder()
            .setAvailableCommands(cmds.build())
            .setPlayWhenReady(m.playing, PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaybackState(STATE_READY)
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(w.index)
            .setContentPositionMs(if (m.playing) PositionSupplier.getExtrapolating(posMs, 1f) else PositionSupplier.getConstant(posMs))
            .setShuffleModeEnabled(ui.random == true)
            .setRepeatMode(if (sp && m.repeatMode == "track") REPEAT_MODE_ONE else if (ui.repeat == true) REPEAT_MODE_ALL else REPEAT_MODE_OFF)
            .setDeviceInfo(device)
            .setDeviceVolume(vol)
            .build()
    }

    private fun run(block: suspend () -> Unit): ListenableFuture<*> {
        val f = SettableFuture.create<Any?>()
        scope.launch {
            try { block() } catch (e: Exception) { Redact.w("RemotePlayer", "command failed", e) }
            finally { f.set(null); refreshOnMain() }
        }
        return f
    }

    private fun refreshOnMain() { android.os.Handler(applicationLooper).post { invalidateState() } }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = run { if (playWhenReady) hub.play() else hub.pause() }
    override fun handleStop() = run { hub.stop() }

    /** Část fronty, kterou systém zná – čísla skladeb v příkazech od něj jsou v ní. */
    private var shown = QueueWindow(0, 1, 0)

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val m = hub.ui.value.media
        val cur = if (m?.spotifyControl == true) 1 else m?.pos ?: 0
        val index = if (mediaItemIndex == C_INDEX_UNSET) mediaItemIndex else shown.start + mediaItemIndex
        return run {
            when (val a = seekAction(index, cur, seekCommand, m?.spotifyControl == true)) {
                SeekAction.Next -> hub.next()
                SeekAction.Previous -> hub.prev()
                SeekAction.InTrack -> hub.seek(positionMs.coerceAtLeast(0) / 1000.0)
                is SeekAction.Play -> hub.g.api.media("queue_play", a.index, cls = RequestClass.IDEMPOTENT_WRITE).also { hub.g.server.refreshSoon() }
                SeekAction.None -> Unit
            }
        }
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean) = run { hub.setRandom(shuffleModeEnabled) }
    override fun handleSetRepeatMode(repeatMode: Int) = run {
        if (hub.ui.value.media?.spotifyControl == true)
            hub.setSpotifyRepeat(when (repeatMode) { REPEAT_MODE_ONE -> "track"; REPEAT_MODE_ALL -> "context"; else -> "off" })
        else hub.setRepeat(repeatMode != REPEAT_MODE_OFF)
    }

    // ---- hardwarová tlačítka hlasitosti (VolumeController: okamžitě lokálně, debounce + coalescing na server)
    private fun currentPercent() = hub.volume.volume.value ?: hub.ui.value.volume ?: 0

    /** Posun o [delta] dílků; výsledek sedí na mřížce kroků, aby ukazatel v panelu neskákal. */
    private fun moveLevels(delta: Int) {
        val st = VolumeSteps(step())
        hub.volume.set(st.toPercent(st.toLevel(currentPercent()) + delta))
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        hub.volume.set(VolumeSteps(step()).toPercent(deviceVolume)); return Futures.immediateVoidFuture()
    }
    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        moveLevels(+1); return Futures.immediateVoidFuture()
    }
    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        moveLevels(-1); return Futures.immediateVoidFuture()
    }
    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        if (muted) hub.volume.set(0); return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    internal sealed interface SeekAction {
        data object Next : SeekAction
        data object Previous : SeekAction
        data object InTrack : SeekAction
        data class Play(val index: Int) : SeekAction
        data object None : SeekAction
    }

    /** Skladby od [start] (pořadí ve frontě na serveru), celkem [size]; hraje [index]-tá z nich. */
    internal data class QueueWindow(val start: Int, val size: Int, val index: Int)

    internal companion object {
        /** Víc skladeb by systému nešlo předat; u delší fronty se ukazuje okolí té, co hraje. */
        const val MAX_QUEUE = 500

        fun queueWindow(m: cz.rpicore.app.core.model.MediaState): QueueWindow = when {
            m.spotifyControl -> QueueWindow(0, 3, 1)
            !m.controllable -> QueueWindow(0, 1, 0)
            else -> {
                val len = (m.qlen ?: 1).coerceAtLeast(1)
                val pos = (m.pos ?: 0).coerceIn(0, len - 1)
                val start = (pos - MAX_QUEUE / 2).coerceIn(0, maxOf(0, len - MAX_QUEUE))
                QueueWindow(start, minOf(len, MAX_QUEUE), pos - start)
            }
        }

        private const val C_TIME_UNSET = androidx.media3.common.C.TIME_UNSET
        private const val C_INDEX_UNSET = androidx.media3.common.C.INDEX_UNSET

        /**
         * What a system button means. On the last song Media3 sends „další“ without a target ([C_INDEX_UNSET]);
         * it goes to the server too, which goes on with the library.
         */
        fun seekAction(index: Int, cur: Int, command: Int, spotify: Boolean): SeekAction = when {
            index != cur && (command == COMMAND_SEEK_TO_NEXT || command == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) -> SeekAction.Next
            index == C_INDEX_UNSET -> SeekAction.None
            index == cur -> SeekAction.InTrack
            index == cur - 1 && (command == COMMAND_SEEK_TO_PREVIOUS || command == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) -> SeekAction.Previous
            spotify -> if (index > cur) SeekAction.Next else SeekAction.Previous
            else -> SeekAction.Play(index)
        }
    }
}

@Suppress("unused") private fun Uri.isHttp() = scheme == "http" || scheme == "https"
