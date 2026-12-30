package cz.rpicore.app.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

enum class EndpointMode { AUTO, FORCE_LOCAL, FORCE_TAILSCALE }
enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class VolumeTarget { AUTO, PLAYER, BT_SPEAKER }

/** Vše, co si appka pamatuje (mimo heslo/cookies – ty jsou v [CredentialStore]). */
data class AppSettings(
    val onboarded: Boolean = false,
    val localUrl: String = "",
    val tailscaleUrl: String = "",
    val localEnabled: Boolean = true,
    val tailscaleEnabled: Boolean = true,
    val endpointMode: EndpointMode = EndpointMode.AUTO,
    val piholeLocalUrl: String = "",
    val piholeTailscaleUrl: String = "",
    /** WLED address of this device only, blank = the one from the server ([wledServerUrl]). */
    val wledUrl: String = "",
    /** The address from the last `/api/status`, so that the widget and the watch know it without the server too. */
    val wledServerUrl: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** "system" | "cs" | "en" */
    val language: String = "system",
    val dynamicColor: Boolean = false,
    // média
    val mediaSessionEnabled: Boolean = true,
    /** Přehrávač v oznámení i pro Spotify Connect (výchozí ne – Spotify má vlastní ovládání). */
    val mediaSessionSpotify: Boolean = false,
    val volumeStep: Int = 5,
    val volumeTarget: VolumeTarget = VolumeTarget.AUTO,
    val mediaGraceMin: Int = 10,
    // kamera na mobilních datech
    /** Obraz a záznamy v menší kvalitě. */
    val mobileSaver: Boolean = true,
    /** Přednačítat sousední záznamy. */
    val mobilePreload: Boolean = true,
    // oznámení
    val notificationsEnabled: Boolean = false,
    /** true = služba na popředí s trvalým oznámením (okamžitá upozornění); false = jen kontrola každých 15 min. */
    val eventServiceEnabled: Boolean = true,
    val disabledCategories: Set<String> = emptySet(),
    val mutedModules: Set<String> = emptySet(),
    val onlyImportant: Boolean = false,
    val quietHoursEnabled: Boolean = false,
    val quietFromMin: Int = 22 * 60,
    val quietToMin: Int = 7 * 60,
    val motionCooldownSec: Int = 60,
    val alertCooldownMin: Int = 15,
    val pollIntervalSec: Int = 20,
    val serverFingerprint: String = "",
) {
    /** Where the WLED strip is, blank = there is none. */
    val wled: String get() = wledUrl.ifBlank { wledServerUrl }

    /** The server says [url]. An own address that is the same is dropped, so that the next change on the server is followed. */
    fun withServerWled(url: String) = copy(wledServerUrl = url, wledUrl = if (wledUrl.trimEnd('/') == url) "" else wledUrl)
}

private val Context.ds: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store = context.applicationContext.ds

    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val localUrl = stringPreferencesKey("local_url")
        val tsUrl = stringPreferencesKey("ts_url")
        val localEn = booleanPreferencesKey("local_en")
        val tsEn = booleanPreferencesKey("ts_en")
        val mode = stringPreferencesKey("ep_mode")
        val phLocal = stringPreferencesKey("pihole_local")
        val phTs = stringPreferencesKey("pihole_ts")
        val wled = stringPreferencesKey("wled_url")
        val wledServer = stringPreferencesKey("wled_server_url")
        val theme = stringPreferencesKey("theme")
        val lang = stringPreferencesKey("language")
        val dyn = booleanPreferencesKey("dynamic_color")
        val mediaEn = booleanPreferencesKey("media_session")
        val mediaSp = booleanPreferencesKey("media_session_spotify")
        val evSvc = booleanPreferencesKey("event_service")
        val volStep = intPreferencesKey("vol_step")
        val volTarget = stringPreferencesKey("vol_target")
        val grace = intPreferencesKey("media_grace")
        val mobSave = booleanPreferencesKey("mobile_saver")
        val mobPre = booleanPreferencesKey("mobile_preload")
        val notifEn = booleanPreferencesKey("notif_en")
        val disCat = stringSetPreferencesKey("notif_disabled_cat")
        val muted = stringSetPreferencesKey("notif_muted_mod")
        val onlyImp = booleanPreferencesKey("notif_only_important")
        val quietEn = booleanPreferencesKey("quiet_en")
        val quietFrom = intPreferencesKey("quiet_from")
        val quietTo = intPreferencesKey("quiet_to")
        val motionCd = intPreferencesKey("motion_cd")
        val alertCd = intPreferencesKey("alert_cd")
        val poll = intPreferencesKey("poll_sec")
        val fp = stringPreferencesKey("fingerprint")
    }

    private fun Preferences.toSettings() = AppSettings(
        onboarded = this[K.onboarded] ?: false,
        localUrl = this[K.localUrl] ?: "",
        tailscaleUrl = this[K.tsUrl] ?: "",
        localEnabled = this[K.localEn] ?: true,
        tailscaleEnabled = this[K.tsEn] ?: true,
        endpointMode = enumOr(this[K.mode], EndpointMode.AUTO),
        piholeLocalUrl = this[K.phLocal] ?: "",
        piholeTailscaleUrl = this[K.phTs] ?: "",
        wledUrl = this[K.wled] ?: "",
        wledServerUrl = this[K.wledServer] ?: "",
        themeMode = enumOr(this[K.theme], ThemeMode.SYSTEM),
        language = this[K.lang] ?: "system",
        dynamicColor = this[K.dyn] ?: false,
        mediaSessionEnabled = this[K.mediaEn] ?: true,
        mediaSessionSpotify = this[K.mediaSp] ?: false,
        eventServiceEnabled = this[K.evSvc] ?: true,
        volumeStep = this[K.volStep] ?: 5,
        volumeTarget = enumOr(this[K.volTarget], VolumeTarget.AUTO),
        mediaGraceMin = this[K.grace] ?: 10,
        mobileSaver = this[K.mobSave] ?: true,
        mobilePreload = this[K.mobPre] ?: true,
        notificationsEnabled = this[K.notifEn] ?: false,
        disabledCategories = this[K.disCat] ?: emptySet(),
        mutedModules = this[K.muted] ?: emptySet(),
        onlyImportant = this[K.onlyImp] ?: false,
        quietHoursEnabled = this[K.quietEn] ?: false,
        quietFromMin = this[K.quietFrom] ?: (22 * 60),
        quietToMin = this[K.quietTo] ?: (7 * 60),
        motionCooldownSec = this[K.motionCd] ?: 60,
        alertCooldownMin = this[K.alertCd] ?: 15,
        pollIntervalSec = this[K.poll] ?: 20,
        serverFingerprint = this[K.fp] ?: "",
    )

    val flow: StateFlow<AppSettings> = store.data.map { it.toSettings() }
        .stateIn(scope, SharingStarted.Eagerly, runBlocking { store.data.first().toSettings() })

    val current: AppSettings get() = flow.value

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { p ->
            val n = transform(p.toSettings())
            p[K.onboarded] = n.onboarded
            p[K.localUrl] = n.localUrl
            p[K.tsUrl] = n.tailscaleUrl
            p[K.localEn] = n.localEnabled
            p[K.tsEn] = n.tailscaleEnabled
            p[K.mode] = n.endpointMode.name
            p[K.phLocal] = n.piholeLocalUrl
            p[K.phTs] = n.piholeTailscaleUrl
            p[K.wled] = n.wledUrl
            p[K.wledServer] = n.wledServerUrl
            p[K.theme] = n.themeMode.name
            p[K.lang] = n.language
            p[K.dyn] = n.dynamicColor
            p[K.mediaEn] = n.mediaSessionEnabled
            p[K.mediaSp] = n.mediaSessionSpotify
            p[K.evSvc] = n.eventServiceEnabled
            p[K.volStep] = n.volumeStep.coerceIn(1, 20)
            p[K.volTarget] = n.volumeTarget.name
            p[K.grace] = n.mediaGraceMin.coerceIn(0, 120)
            p[K.mobSave] = n.mobileSaver
            p[K.mobPre] = n.mobilePreload
            p[K.notifEn] = n.notificationsEnabled
            p[K.disCat] = n.disabledCategories
            p[K.muted] = n.mutedModules
            p[K.onlyImp] = n.onlyImportant
            p[K.quietEn] = n.quietHoursEnabled
            p[K.quietFrom] = n.quietFromMin
            p[K.quietTo] = n.quietToMin
            p[K.motionCd] = n.motionCooldownSec.coerceIn(0, 3600)
            p[K.alertCd] = n.alertCooldownMin.coerceIn(1, 24 * 60)
            p[K.poll] = n.pollIntervalSec.coerceIn(5, 300)
            p[K.fp] = n.serverFingerprint
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(v: String?, def: E): E =
        v?.let { s -> enumValues<E>().firstOrNull { it.name == s } } ?: def
}
