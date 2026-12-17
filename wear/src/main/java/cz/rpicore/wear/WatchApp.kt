package cz.rpicore.wear

import android.app.Application
import android.content.Context
import cz.rpicore.app.core.data.CredentialStore
import cz.rpicore.app.core.data.ServerRepository
import cz.rpicore.app.core.data.SettingsStore
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.core.net.EndpointManager
import cz.rpicore.app.core.net.Http10
import cz.rpicore.app.core.net.HttpProber
import cz.rpicore.app.core.net.NetworkMonitor
import cz.rpicore.app.core.net.Prober
import cz.rpicore.app.core.net.ProbeResult
import cz.rpicore.app.core.net.RpiApi
import cz.rpicore.app.core.net.RpiClient
import cz.rpicore.app.core.net.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Závislosti appky hodinek. Cesty k RPIcore: lokální adresa a Tailscale přímo (Wi-Fi/LTE hodinek)
 * a „přes telefon“ (Data Layer) jako poslední možnost – [EndpointManager] vybírá automaticky.
 */
class WatchGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(context, scope)
    val credentials = CredentialStore(context)
    val phone = PhoneLink(context)
    val http: OkHttpClient = Http10.client().newBuilder().addInterceptor(phone.interceptor).build()
    private val direct: HttpProber = HttpProber(Http10.client())
    private val prober: Prober = object : Prober {
        override suspend fun probe(id: EndpointId, base: okhttp3.HttpUrl): ProbeResult =
            if (id == EndpointId.PHONE) phone.probe() else direct.probe(id, base)
    }
    val endpoints: EndpointManager = EndpointManager(scope, prober)
    val client = RpiClient(endpoints, object : Secrets {
        override var password: String?
            get() = credentials.password
            set(v) { credentials.password = v }
        override fun cookie(hostKey: String) = credentials.cookie(hostKey)
        override fun setCookie(hostKey: String, value: String?) = credentials.setCookie(hostKey, value)
    }, http)
    val api = RpiApi(client)
    /** Stažené klipy kamery – smažou se hodinu po posledním přehrání. */
    val clips = cz.rpicore.app.core.media.ClipCache(java.io.File(context.cacheDir, "clips"), maxBytes = 60L * 1024 * 1024)
        .also { c -> scope.launch(Dispatchers.IO) { c.prune() } }
    val server = ServerRepository(client, scope)
    val wled = Wled(this)
    private val network = NetworkMonitor(context) { endpoints.onNetworkChanged(it) }

    fun start() {
        cz.rpicore.app.core.i18n.I18n.lang = cz.rpicore.app.core.i18n.I18n.resolve(settings.current.language)
        scope.launch {
            settings.flow.map { it.language }.distinctUntilChanged()
                .collect { cz.rpicore.app.core.i18n.I18n.lang = cz.rpicore.app.core.i18n.I18n.resolve(it) }
        }
        endpoints.setPhoneRelay(true)
        endpoints.applySettings(settings.current)
        network.start()
        endpoints.start()
        scope.launch {
            settings.flow.map { Triple(it.localUrl to it.tailscaleUrl, it.localEnabled to it.tailscaleEnabled, it.endpointMode) }
                .distinctUntilChanged().collect { endpoints.applySettings(settings.current) }
        }
        // Nová data z appky → obnovit dlaždici a komplikace (Glance.push sám omezuje četnost).
        scope.launch {
            server.status.map { st -> st?.let { Triple(it.climate?.temperature?.let { t -> Math.round(t * 2) }, it.feeder?.nextFeed, it.media?.title) } }
                .distinctUntilChanged().collect { if (it != null) Glance.push(context) }
        }
        // První spuštění: převzít adresy (a heslo) z telefonu, ať hodinky fungují i samostatně bez psaní.
        scope.launch { if (settings.current.localUrl.isBlank() && settings.current.tailscaleUrl.isBlank()) syncFromPhone() }
    }

    /** Převezme nastavení z telefonu (adresy, WLED, heslo). Vrací chybu, nebo null při úspěchu. */
    suspend fun syncFromPhone(): String? {
        val p = phone.ping(withPassword = true) ?: return "Telefon s appkou RPIcore není dostupný"
        if (p.localUrl.isBlank() && p.tailscaleUrl.isBlank()) return "V telefonu není nastavený server"
        settings.update {
            it.copy(onboarded = true, localUrl = p.localUrl, tailscaleUrl = p.tailscaleUrl, localEnabled = p.localEnabled,
                tailscaleEnabled = p.tailscaleEnabled, wledUrl = p.wledUrl.ifBlank { it.wledUrl })
        }
        if (!p.password.isNullOrEmpty() && p.password != credentials.password) {
            credentials.clearCookies()
            credentials.password = p.password
            client.invalidPasswordAcknowledged()
        }
        endpoints.recheckNow()
        server.refreshSoon()
        return null
    }
}

class WatchApp : Application() {
    lateinit var graph: WatchGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = WatchGraph(this).also { it.start() }
        INSTANCE = this
    }

    companion object {
        lateinit var INSTANCE: WatchApp
            private set
        val graph: WatchGraph get() = INSTANCE.graph
    }
}
