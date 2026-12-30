package cz.rpicore.app.core.model

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.arr
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.long
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.objects
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.json.strings
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Oprávnění serveru (`webui/rights.py`, stejné názvy i pořadí). [READ], [CONFIG] a [MODULES] jdou dát i jen pro jeden
 * modul: `config:camera`.
 */
object Perm {
    const val READ = "read"
    const val CONFIG = "config"
    const val MODULES = "modules"
    const val VIEW_STREAM = "view_stream"
    const val TALK = "talk"
    const val RECORDING = "recording"
    const val SNAPSHOT = "snapshot"
    const val MOTION = "motion"
    const val FILES_VIEW = "files_view"
    const val FILES = "files"
    const val FEEDER = "feeder"
    const val CAST = "cast"
    const val LOGS = "logs"
    const val SYSTEM = "system"
    const val CONSOLE = "console"
    const val ADMIN = "admin"
    private val LABELS = mapOf(
        READ to "Vidět stav a nastavení", CONFIG to "Měnit nastavení", MODULES to "Ovládat a spouštět", VIEW_STREAM to "Stream kamery",
        TALK to "Interkom", RECORDING to "Nahrávání", SNAPSHOT to "Snímky", MOTION to "Režim kamery Doma / Pryč",
        FILES_VIEW to "Prohlížet záznamy", FILES to "Mazat záznamy", FEEDER to "Krmítko", CAST to "Google Cast", LOGS to "Logy",
        SYSTEM to "Restart a systém", CONSOLE to "Terminál a příkazy", ADMIN to "Správa přístupu",
    )
    val ALL = LABELS.keys.toList()

    /** Oprávnění, které je součástí jiných: kdo má jedno z nich, má i tohle. */
    private val PART_OF = mapOf(READ to listOf(CONFIG, MODULES), FILES_VIEW to listOf(FILES), LOGS to listOf(CONSOLE), SYSTEM to listOf(CONSOLE))

    fun label(perm: String) = LABELS[perm.substringBefore(':')] ?: perm

    /** Je mezi tím, co někdo smí ([have]), oprávnění [need]? */
    fun allows(have: Collection<String>, need: String): Boolean {
        val module = need.substringAfter(':', "")
        val right = need.substringBefore(':')
        return (listOf(right) + PART_OF[right].orEmpty()).any { it in have || module.isNotEmpty() && "$it:$module" in have }
    }

    /** Oprávnění od serveru, který ještě nemá role: stejné názvy tam dovolovaly víc. */
    internal fun fromOld(have: Set<String>) = if (CONFIG in have) have + ADMIN else have
}

/** Role zařízení; co smí, určuje server (`webui/rights.py`) a jde to na něm změnit. */
enum class Role(val id: String, val label: String, val about: String) {
    READ("read", "Čtení", "Jen se dívá. Nic nemění a nic nespouští."),
    EDITOR("editor", "Editor", "Mění nastavení, ale nic nespouští, nevypíná a nenahrává."),
    ADMIN("admin", "Admin", "Může všechno. Doma a přes Tailscale nepotřebuje heslo."),
    DEFAULT("default", "Výchozí", "Zařízení, kterým zatím nikdo nedal jinou roli."),
    CUSTOM("custom", "Vlastní", "Oprávnění jen pro tohle zařízení.");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** Names of the server's modules, the same as in the panel. */
object Modules {
    private val TITLES = mapOf(
        "fishfeeder" to "Krmítko", "camera" to "Kamera", "media" to "Média", "smarthome" to "Chytrá domácnost",
        "automation" to "Automatizace", "googlecast" to "Google Cast", "network" to "Síť", "storage" to "Úložiště",
        "tunnel" to "Tunel", "utility" to "Monitor", "dev" to "Vývoj", "webui" to "Web UI",
    )
    fun title(id: String) = TITLES[id] ?: id

    /** By the name that is shown, in the order of this language ("Média" before "Monitor"). */
    val byTitle: Comparator<String> = Comparator { a, b ->
        java.text.Collator.getInstance(I18n.locale).compare(I18n.tr(title(a)), I18n.tr(title(b)))
    }
}

enum class ModStatus(val label: String) {
    RUNNING("běží"), STOPPED("zastaveno"), ERROR("chyba"), DISABLED("vypnuto"), NOT_LOADED("nenačteno"), UNKNOWN("?");
    companion object {
        fun of(s: String?) = when (s) {
            "running" -> RUNNING; "stopped" -> STOPPED; "error" -> ERROR; "disabled" -> DISABLED; else -> UNKNOWN
        }
    }
}

data class ModuleInfo(val name: String, val status: ModStatus, val version: String, val description: String, val autoStart: Boolean, val loaded: Boolean)

data class Stats(
    val cpuPercent: Double?, val cpuFreqMhz: Double?, val cpuTemp: Double?, val ramPercent: Double?, val ramUsedMb: Double?,
    val ramTotalMb: Double?, val diskPercent: Double?, val diskFreeGb: Double?, val netSentMb: Double?, val netRecvMb: Double?,
) {
    companion object {
        fun parse(j: JsonElement?) = Stats(
            j["cpu_percent"].double, j["cpu_freq_mhz"].double, j["cpu_temp"].double, j["ram_percent"].double,
            j["ram_used_mb"].double, j["ram_total_mb"].double, j["disk_percent"].double, j["disk_free_gb"].double,
            j["net_sent_mb"].double, j["net_recv_mb"].double,
        )
    }
}

data class Advice(val status: String, val issues: List<String>, val candidates: List<Pair<String, Double?>>, val autoStop: Boolean) {
    val stressed get() = status == "stressed" || issues.isNotEmpty()
    /** What is wrong, in words. */
    val reasons get() = issues.map { ISSUES[it] ?: it }
    companion object {
        /** The server has fixed English names for them. */
        val ISSUES = mapOf("overheating" to "přehřívání", "high CPU" to "vysoké vytížení CPU", "high RAM" to "málo paměti RAM")
        fun parse(j: JsonElement?) = Advice(
            j["status"].str ?: "ok", j["issues"].strings(),
            j["candidates"].objects().map { it["module"].str.orEmpty() to it["cost"].double }, j["auto_stop"].bool == true,
        )
    }
}

data class HostInfo(val hostname: String, val time: String, val uptimeS: Long, val ip: String, val zone: java.time.ZoneId? = null)

data class FeedRecord(val ts: String, val source: String, val result: String, val cycles: Int?) {
    companion object {
        fun parse(j: JsonElement?) = j.obj?.let { FeedRecord(it["ts"].str.orEmpty(), it["source"].str.orEmpty(), it["result"].str.orEmpty(), it["cycles"].int) }
    }
}

data class FeederState(
    val feeding: Boolean, val progress: Pair<Int, Int>, val feedStarted: Double?, val relayOn: Boolean,
    val feedTimes: List<String>, val scheduleEnabled: Boolean, val scheduleMode: String, val cycleDays: List<List<String>>,
    val cycleStart: String?, val cycleDay: Int?, val todayTimes: List<String>, val nextFeed: String?, val lastFeed: FeedRecord?,
    val cycles: Int, val pulseOnMs: Int, val gapMs: Int, val pauseMs: Int, val durationS: Double?, val relayPin: Int?, val gpioBackend: String?, val now: String? = null, val relayActiveHigh: Boolean = true,
) {
    companion object {
        fun parse(j: JsonElement?): FeederState? {
            val o = j.obj ?: return null
            val p = o["progress"].arr
            return FeederState(
                feeding = o["feeding"].bool == true,
                progress = (p?.get(0).int ?: 0) to (p?.get(1).int ?: 0),
                feedStarted = o["feed_started"].double,
                relayOn = o["relay_on"].bool == true,
                feedTimes = o["feed_times"].strings(),
                scheduleEnabled = o["schedule_enabled"].bool ?: true,
                scheduleMode = o["schedule_mode"].str ?: "daily",
                cycleDays = o["cycle_days"].arr?.map { it.strings() } ?: emptyList(),
                cycleStart = o["cycle_start"].str,
                cycleDay = o["cycle_day"].int,
                todayTimes = o["today_times"].strings(),
                nextFeed = o["next_feed"].str,
                lastFeed = FeedRecord.parse(o["last_feed"]),
                cycles = o["cycles"].int ?: 1,
                pulseOnMs = o["pulse_on_ms"].int ?: 500,
                gapMs = o["gap_ms"].int ?: 0,
                pauseMs = o["pause_ms"].int ?: 0,
                durationS = o["duration_s"].double,
                relayPin = o["relay_pin"].int,
                gpioBackend = o["gpio_backend"].str,
                now = o["now"].str,
                relayActiveHigh = o["relay_active_high"].bool != false,
            )
        }
    }
}

/** `status.media` (+ volitelná pole S-3). Spotify má `cover`, MPD obal nemá (S-2). */
data class MediaState(
    val source: String, val state: String, val title: String, val artist: String, val album: String?,
    val radio: Boolean, val elapsed: Double?, val duration: Double?, val volume: Int?, val pos: Int?, val qlen: Int?,
    val cover: String?, val client: String?, val file: String?, val repeat: Boolean?, val random: Boolean?,
    val receivedAtMs: Long, val autoplay: Boolean? = null,
    /** Spotify Soloist: RPIcore ho umí ovládat (server `media.spotify_control`). librespot ne. */
    val controls: Boolean = false, val shuffle: Boolean? = null, val repeatMode: String? = null,
    val spotifyVolume: Int? = null, val context: String? = null, val contextType: String? = null,
    val actions: List<String> = emptyList(),
) {
    val isSpotify get() = source == "spotify"
    /** Spotify Connect přes Soloist – play/pauza/další/posun/náhodně/opakování/hlasitost jdou přes RPIcore. */
    val spotifyControl get() = isSpotify && controls
    /** Přehrávání jde ovládat z RPIcore (MPD nebo Spotify Soloist; ne librespot ani telefon přes BT). */
    val controllable get() = !isExternal || spotifyControl
    /** Posun ve skladbě: MPD mimo rádio, nebo Spotify přes Soloist. */
    val seekable get() = controllable && !radio && (duration ?: 0.0) > 0
    /** Telefon hraje do RPIcore přes Bluetooth (přijímač) – ovládá se v telefonu. */
    val isBluetooth get() = source == "bluetooth"
    /** Přehrávání mimo MPD (Spotify Connect, telefon přes Bluetooth): obal, fronta a knihovna nejsou z MPD. */
    val isExternal get() = isSpotify || isBluetooth
    val playing get() = state == "play"
    val active get() = state == "play" || state == "pause"
    val offline get() = state == "offline"

    /** Interpolace pozice mezi polly (jako `seekTick` ve WebUI). */
    fun elapsedAt(nowMs: Long): Double? {
        val e = elapsed ?: return null
        val v = if (playing) e + (nowMs - receivedAtMs) / 1000.0 else e
        return duration?.takeIf { it > 0 }?.let { v.coerceAtMost(it) } ?: v
    }

    companion object {
        private val REPEAT_MODES = setOf("off", "context", "track")
        fun parse(j: JsonElement?, now: Long): MediaState? {
            val o = j.obj ?: return null
            return MediaState(
                source = o["source"].str ?: "mpd", state = o["state"].str ?: "offline",
                title = o["title"].str.orEmpty(), artist = o["artist"].str.orEmpty(), album = o["album"].str?.takeIf { it.isNotBlank() },
                radio = o["radio"].bool == true, elapsed = o["elapsed"].double, duration = o["duration"].double,
                volume = o["volume"].double?.toInt(), pos = o["pos"].int, qlen = o["qlen"].int, cover = o["cover"].str?.takeIf { it.isNotBlank() },
                client = o["client"].str, file = o["file"].str, repeat = o["repeat"].bool, random = o["random"].bool, receivedAtMs = now,
                autoplay = o["autoplay"].bool,
                controls = o["controls"].bool == true, shuffle = o["shuffle"].bool, repeatMode = o["repeat"].str?.takeIf { it in REPEAT_MODES },
                spotifyVolume = o["spotify_volume"].double?.toInt(), context = o["context"].str?.takeIf { it.isNotBlank() },
                contextType = o["context_type"].str?.takeIf { it.isNotBlank() }, actions = o["actions"].strings(),
            )
        }
    }
}

/** Čidlo klimatu BME280 (modul utility, `status.climate`). Trendy = změna za poslední hodinu. */
data class Climate(
    val model: String?, val ts: Double?, val temperature: Double?, val humidity: Double?, val pressure: Double?,
    val pressureSea: Double?, val tempMin: Double?, val tempMax: Double?, val spanH: Double?,
    val trendT: Double?, val trendH: Double?, val trendP: Double?, val error: String?, val stale: Boolean,
) {
    val hasData get() = ts != null && temperature != null
    companion object {
        fun parse(j: JsonElement?): Climate? {
            val o = j.obj ?: return null
            if (o["enabled"].bool == false) return null
            val t = o["trend"]
            return Climate(o["model"].str, o["ts"].double, o["temperature"].double, o["humidity"].double, o["pressure"].double,
                o["pressure_sea"].double, o["temp_min"].double, o["temp_max"].double, o["span_h"].double,
                t["temperature"].double, t["humidity"].double, t["pressure"].double, o["error"].str, o["stale"].bool == true)
        }
    }
}

/** What the camera does right now (`status.camera`). null = it doesn't run, no right to see it, or an older server. */
data class CameraLive(val mode: String, val recording: Boolean, val frameAgeS: Double?, val reason: String? = null) {
    val home get() = mode == "home"
    /** Why there is no picture to show, null = there is one. */
    val problem get() = when {
        home -> "Režim Doma – kamera je neaktivní."
        reason != null -> reason
        frameAgeS == null -> "Čekám na obraz…"
        frameAgeS > 10 -> "Kamera teď neposílá obraz"
        else -> null
    }
    companion object {
        fun parse(j: JsonElement?): CameraLive? = j.obj?.let { CameraLive(it["mode"].str ?: "away", it["is_recording"].bool == true, it["frame_age_s"].double, it["problem"].str) }
    }
}

data class Status(
    val modules: Map<String, ModuleInfo>,
    val available: List<String>,
    val stats: Stats,
    val advice: Advice,
    val host: HostInfo,
    val feeder: FeederState?,
    val media: MediaState?,
    val climate: Climate?,
    val perms: Set<String>,
    val isAdmin: Boolean,
    val clientIp: String,
    val fetchedAtMs: Long,
    val raw: JsonObject,
    val camera: CameraLive? = null,
) {
    /** Where the server put a `config.yaml` that it couldn't read; it runs with the last good one. */
    val configBroken get() = raw["config_broken"].str?.takeIf { it.isNotBlank() }
    /** The WLED address set on the server ("" = none), null = an older server doesn't say. */
    val wledUrl get() = raw["wled_url"].str
    /** Is Pi-hole on the Pi? null = an older server doesn't say. */
    val pihole get() = raw["pihole"].bool
    /** Role zařízení, null = starší server role nemá. */
    val role get() = Role.of(raw["role"].str)
    /** Smí tohle zařízení aspoň jedno z [needs]? null = oprávnění není potřeba. */
    fun can(vararg needs: String?) = needs.any { it == null || Perm.allows(perms, it) }
    /** Je pro tohle zařízení na stránce modulu co vidět? */
    fun sees(module: String) = can("${Perm.READ}:$module") || SEES[module].orEmpty().any { can(it) }
    fun module(name: String): ModuleInfo = modules[name] ?: ModuleInfo(name, ModStatus.NOT_LOADED, "", "", autostart[name] ?: false, false)
    fun running(name: String) = modules[name]?.status == ModStatus.RUNNING
    val autostart: Map<String, Boolean> get() = raw["autostart"].obj?.mapValues { it.value.bool == true } ?: emptyMap()

    companion object {
        private val SEES = mapOf(
            "fishfeeder" to listOf(Perm.FEEDER), "googlecast" to listOf(Perm.CAST),
            "camera" to listOf(Perm.VIEW_STREAM, Perm.TALK, Perm.RECORDING, Perm.SNAPSHOT, Perm.MOTION, Perm.FILES_VIEW),
        )

        fun parse(j: JsonElement, now: Long = System.currentTimeMillis()): Status {
            val o = j.obj ?: JsonObject(emptyMap())
            val mods = o["modules"].obj?.mapValues { (name, m) ->
                ModuleInfo(name, ModStatus.of(m["status"].str), m["version"].str.orEmpty(), m["description"].str.orEmpty(),
                    m["config"]["auto_start"].bool == true, true)
            } ?: emptyMap()
            val h = o["host"]
            return Status(
                modules = mods,
                available = o["available"].strings(),
                stats = Stats.parse(o["stats"]),
                advice = Advice.parse(o["advice"]),
                host = HostInfo(h["hostname"].str.orEmpty(), h["time"].str.orEmpty(), h["uptime_s"].long ?: 0, h["ip"].str.orEmpty(), PiTime.parse(h.obj, now)),
                feeder = FeederState.parse(o["feeder"]),
                media = MediaState.parse(o["media"], now),
                climate = Climate.parse(o["climate"]),
                perms = o["perms"].strings().toSet().let { if (o["role"].str == null) Perm.fromOld(it) else it },
                isAdmin = o["is_admin"].bool == true,
                clientIp = o["client_ip"].str.orEmpty(),
                fetchedAtMs = now,
                raw = o,
                camera = CameraLive.parse(o["camera"]),
            )
        }
    }
}
