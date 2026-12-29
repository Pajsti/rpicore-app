package cz.rpicore.app.core.net

import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.jsonObjectOf
import cz.rpicore.app.core.json.toJsonElement
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import cz.rpicore.app.core.net.RequestClass.IDEMPOTENT_WRITE as IDEM
import cz.rpicore.app.core.net.RequestClass.READ
import cz.rpicore.app.core.net.RequestClass.TOGGLE
import cz.rpicore.app.core.net.RequestClass.UNSAFE

/**
 * Typované fasády nad [RpiClient] – každá deklaruje třídu požadavku (ARCHITECTURE §5.4).
 * Volání odpovídají API_MAPPING §5 (✅ = totéž volá WebUI). Žádná volání mimo dokument.
 */
class RpiApi(val c: RpiClient) {

    // ---------- moduly / server (§3.3)
    suspend fun module(action: String, name: String) =
        c.post("/api/module", jsonObjectOf("action" to action, "module" to name), if (action == "restart") UNSAFE else IDEM)

    suspend fun server(action: String) = c.post("/api/server", jsonObjectOf("action" to action), UNSAFE)
    /**
     * Pevné systémové akce bez obecného shellu (jdou i přes relay hodinek): `reboot`, `poweroff`,
     * `fan` / `fan_on` / `fan_off` (rpifan), `mytail` / `mytail_set` (+ key, on),
     * `usb` (stav DACu) / `usb_reset` (znovu načte ovladač; restart RPi nikdy).
     */
    suspend fun system(action: String, key: String? = null, on: Boolean? = null) = c.post("/api/system",
        jsonObjectOf("action" to action, "key" to key, "on" to on),
        when (action) { "fan", "mytail", "usb" -> READ; "reboot", "poweroff" -> UNSAFE; else -> IDEM },
        timeoutMs = if (action.startsWith("mytail") || action.startsWith("usb")) 75_000 else 30_000)
    /** The server ends a command that takes too long: after 60 s, or later when the app waits longer for the answer. */
    suspend fun shell(cmd: String, timeoutMs: Long = 70_000) =
        c.post("/api/shell", jsonObjectOf("cmd" to cmd, "timeout" to maxOf(60, timeoutMs / 1000 - 10)), UNSAFE, timeoutMs)
    /** [target]: "rpicore", or "gateway" = the login in front of the start page, Pi-hole and WLED ("" = the same as RPIcore). */
    suspend fun changePassword(old: String, new: String, target: String = "rpicore") =
        c.post("/api/password", jsonObjectOf("old" to old, "new" to new, "target" to target), UNSAFE)
    suspend fun portalUpdate() = c.post("/api/portal/update", cls = UNSAFE)
    suspend fun config(module: String): JsonElement = c.get("/api/config/$module")
    suspend fun setConfig(module: String, values: Map<String, Any?>) = c.post("/api/config/$module", values.toJsonElement(), IDEM)
    suspend fun logs(n: Int = 400, mod: String? = null): JsonElement =
        c.get("/api/logs?n=$n" + (mod?.takeIf { it.isNotBlank() }?.let { "&mod=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))

    // ---------- soubory kamery
    suspend fun files(folder: String) = c.get("/api/files?folder=$folder")
    suspend fun deleteFile(path: String) = c.post("/api/files/delete", jsonObjectOf("path" to path), UNSAFE)
    /** [low] = záznam v menší kvalitě, asi čtvrtina dat (starší server pošle původní). */
    fun downloadPath(path: String, inline: Boolean, low: Boolean = false) =
        "/api/files/download?path=" + java.net.URLEncoder.encode(path, "UTF-8") + "&inline=" + (if (inline) 1 else 0) + if (low) "&q=low" else ""

    // ---------- WOL / ACL
    suspend fun wolDevices() = c.get("/api/wol/devices")
    suspend fun wolSave(mac: String, name: String, broadcast: String) = c.post("/api/wol/devices", jsonObjectOf("action" to "save", "mac" to mac, "name" to name, "broadcast" to broadcast), IDEM)
    suspend fun wolDelete(mac: String) = c.post("/api/wol/devices", jsonObjectOf("action" to "delete", "mac" to mac), IDEM)
    suspend fun wolWake(mac: String, broadcast: String?) = c.post("/api/wol", jsonObjectOf("mac" to mac, "broadcast" to broadcast?.takeIf { it.isNotBlank() }), IDEM)
    suspend fun acl() = c.get("/api/acl")
    suspend fun aclPost(op: String, body: Map<String, Any?>) = c.post("/api/acl/$op", body.toJsonElement(), IDEM)

    // ---------- kamera (§5.3)
    suspend fun cameraStatus() = c.call("camera", "get_status_info")
    suspend fun cameraMode(mode: String) = c.post("/api/camera/mode", jsonObjectOf("mode" to mode), if (mode == "toggle") TOGGLE else IDEM)
    suspend fun snapshot() = c.post("/api/camera/snapshot", cls = UNSAFE)
    suspend fun record(start: Boolean) = c.post("/api/camera/record/" + (if (start) "start" else "stop"), cls = if (start) UNSAFE else IDEM)
    suspend fun saveClip() = c.call("camera", "save_clip", cls = UNSAFE)
    /**
     * Interkom: kousek hlasu (16 kHz, 16 bitů, mono) pro reproduktor u kamery. [id] je pro každé mluvení nové,
     * [end] = poslední kousek. Vrací, jestli reproduktor už hraje (Bluetooth se připojuje i několik sekund).
     */
    suspend fun talk(id: String, sound: ByteArray, end: Boolean): Boolean =
        c.postBytes("/api/camera/talk?s=$id" + if (end) "&end=1" else "", sound, UNSAFE)["ready"].bool == true
    /** Reproduktory, ze kterých může hrát hlas z interkomu. */
    suspend fun speakers() = c.call("camera", "speakers")
    /** Zahraje v reproduktoru interkomu krátký zvuk a vrátí jeho jméno; vypnutý Bluetooth reproduktor se nejdřív připojuje. */
    suspend fun testSpeaker() = c.call("camera", "speaker_test", cls = UNSAFE, timeoutMs = 45_000)
    /** Ovládací prvky obrazu (rozsahy z kamery + uložené hodnoty). */
    suspend fun cameraControls() = c.call("camera", "camera_controls")
    /** Změní prvky obrazu (expozice, jas…) hned v kameře; [save] = false je jen náhled při tažení posuvníku. */
    suspend fun setCameraControls(values: Map<String, Any?>, save: Boolean) =
        c.call("camera", "set_controls", listOf(values, save), cls = IDEM)

    // ---------- krmítko (§5.2)
    suspend fun feederState() = c.call("fishfeeder", "get_state")
    suspend fun feedNow() = c.call("fishfeeder", "feed_now", cls = UNSAFE)
    suspend fun stopFeeding() = c.call("fishfeeder", "stop_feeding", cls = IDEM)
    suspend fun setSchedule(times: List<String>, enabled: Boolean, mode: String, cycleDays: List<List<String>>, restartCycle: Boolean) =
        c.call("fishfeeder", "set_schedule", listOf(times, enabled, mode, cycleDays, restartCycle), cls = IDEM)
    suspend fun setFeederParams(cycles: Int, pulseOn: Int, gap: Int, pause: Int) =
        c.call("fishfeeder", "set_params", listOf(cycles, pulseOn, gap, pause), cls = IDEM)
    suspend fun testRelay(ms: Int = 500) = c.call("fishfeeder", "test_relay", listOf(ms), cls = UNSAFE)
    suspend fun feederHistory(n: Int = 20) = c.call("fishfeeder", "get_history", listOf(n))
    suspend fun feederLog(n: Int = 80) = c.call("fishfeeder", "get_log", listOf(n))

    // ---------- média (§5.4)
    suspend fun media(method: String, vararg args: Any?, cls: RequestClass = READ, timeoutMs: Long? = null) =
        c.call("media", method, args.toList(), cls = cls, timeoutMs = timeoutMs)
    suspend fun play() = media("play", cls = IDEM)
    suspend fun pauseToggle() = media("pause", cls = TOGGLE)
    suspend fun stopPlayback() = media("stop_playback", cls = IDEM)
    suspend fun next() = media("next_track", cls = TOGGLE)
    suspend fun prev() = media("prev_track", cls = TOGGLE)
    suspend fun seek(sec: Double) = media("seek", sec, cls = IDEM)
    suspend fun setVolume(v: Int) = media("set_volume", v.coerceIn(0, 100), cls = IDEM)
    suspend fun btSetVolume(v: Int) = media("bt_set_volume", v.coerceIn(0, 100), cls = IDEM, timeoutMs = 15_000)
    suspend fun btGetVolume() = media("bt_get_volume", timeoutMs = 15_000)
    suspend fun setRandom(on: Boolean) = media("set_random", on, cls = IDEM)
    suspend fun setRepeat(on: Boolean) = media("set_repeat", on, cls = IDEM)
    /** Spotify Soloist (server `media.spotify_control`): play|pause|toggle|next|prev|seek|shuffle|repeat|volume. */
    suspend fun spotify(action: String, value: Any? = null) =
        media("spotify_control", action, value, cls = if (action in setOf("toggle", "next", "prev")) TOGGLE else IDEM)
    suspend fun spotifyQueue(limit: Int = 20) = media("spotify_queue", limit)

    // Tlačítka, která ovládají to, co právě hraje: Spotify přes Soloist, jinak MPD.
    suspend fun playPauseFor(m: cz.rpicore.app.core.model.MediaState?) = when {
        m?.spotifyControl == true -> spotify(if (m.playing) "pause" else "play")
        m?.active == true -> pauseToggle()
        else -> play()
    }
    suspend fun nextFor(m: cz.rpicore.app.core.model.MediaState?) = if (m?.spotifyControl == true) spotify("next") else next()
    suspend fun prevFor(m: cz.rpicore.app.core.model.MediaState?) = if (m?.spotifyControl == true) spotify("prev") else prev()
    /** Soloist nemá stop → pauza. */
    suspend fun stopFor(m: cz.rpicore.app.core.model.MediaState?) = if (m?.spotifyControl == true) spotify("pause") else stopPlayback()
    suspend fun currentSong() = media("current_song")
    suspend fun playbackStatus() = media("playback_status")

    // ---------- generické volání pro „dlouhý ocas“ modulů
    suspend fun call(module: String, method: String, vararg args: Any?, cls: RequestClass = READ, timeoutMs: Long? = null) =
        c.call(module, method, args.toList(), cls = cls, timeoutMs = timeoutMs)

    suspend fun callKw(module: String, method: String, args: List<Any?>, kwargs: Map<String, Any?>, cls: RequestClass) =
        c.call(module, method, args, kwargs, cls)

    fun empty() = JsonObject(emptyMap())
}
