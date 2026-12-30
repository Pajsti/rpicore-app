package cz.rpicore.app

import android.app.Application
import android.content.Context
import cz.rpicore.app.core.data.CredentialStore
import cz.rpicore.app.core.data.ServerRepository
import cz.rpicore.app.core.data.SettingsStore
import cz.rpicore.app.core.net.EndpointManager
import cz.rpicore.app.core.net.HttpProber
import cz.rpicore.app.core.net.NetworkMonitor
import cz.rpicore.app.core.net.RpiApi
import cz.rpicore.app.core.net.RpiClient
import cz.rpicore.app.core.net.Secrets
import cz.rpicore.app.service.events.EventStore
import cz.rpicore.app.service.events.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Ruční DI kontejner (odchylka od Hiltu v ARCHITECTURE §2: jeden modul, žádné generování kódu,
 * rychlejší build; závislosti jsou explicitní a pro testy se staví ručně stejně jako zde).
 */
class AppGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(context, scope)
    val credentials = CredentialStore(context)

    init {
        cz.rpicore.app.core.i18n.I18n.lang = cz.rpicore.app.core.i18n.I18n.resolve(settings.current.language)
        scope.launch {
            settings.flow.map { it.language }.distinctUntilChanged()
                .collect { cz.rpicore.app.core.i18n.I18n.lang = cz.rpicore.app.core.i18n.I18n.resolve(it) }
        }
    }
    private val baseHttp: OkHttpClient = cz.rpicore.app.core.net.Http10.client()
    val endpoints = EndpointManager(scope, HttpProber(baseHttp))
    val client = RpiClient(endpoints, object : Secrets {
        override var password: String?
            get() = credentials.password
            set(v) { credentials.password = v }
        override fun cookie(hostKey: String) = credentials.cookie(hostKey)
        override fun setCookie(hostKey: String, value: String?) = credentials.setCookie(hostKey, value)
    }, baseHttp)
    val api = RpiApi(client)
    /** Stažené klipy kamery – smažou se čtvrt hodiny po odchodu z aplikace ([ClipCleanup]). */
    val clips = cz.rpicore.app.core.media.ClipCache(java.io.File(context.cacheDir, "clips"), maxBytes = 150L * 1024 * 1024,
            ttlMs = ClipCleanup.KEEP_MIN * 60_000)
        .also { c -> scope.launch(Dispatchers.IO) { c.prune() } }
    val clipQueue = clipQueue()
    val exports = Exports(this).also { e -> scope.launch(Dispatchers.IO) { e.prune() } }
    val server = ServerRepository(client, scope)
    val eventStore = EventStore(context)
    val notifier = Notifier(context, this)
    val media = cz.rpicore.app.service.media.MediaHub(context, this)
    private val network = NetworkMonitor(context) { endpoints.onNetworkChanged(it) }

    fun start() {
        endpoints.applySettings(settings.current)
        network.start()
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(ClipCleanup(this))
        endpoints.start()
        scope.launch {
            settings.flow.map { Triple(it.localUrl to it.tailscaleUrl, it.localEnabled to it.tailscaleEnabled, it.endpointMode) }
                .distinctUntilChanged().collect { endpoints.applySettings(settings.current) }
        }
        // Nová data → překreslit widgety na ploše (WidgetData.push sám omezuje četnost).
        scope.launch {
            server.status.map { st -> st?.let { listOf(it.climate?.temperature?.let { t -> Math.round(t * 2) }, it.feeder?.nextFeed, it.feeder?.feeding, it.media?.title, it.media?.state) } }
                .distinctUntilChanged().collect { if (it != null) cz.rpicore.app.widget.WidgetData.push(context) }
        }
        scope.launch {
            server.status.map { it?.wledUrl }.distinctUntilChanged().collect { url ->
                if (url != null && settings.current.let { it.withServerWled(url) != it }) settings.update { it.withServerWled(url) }
            }
        }
        notifier.createChannels()
        media.start()
        if (settings.current.notificationsEnabled) cz.rpicore.app.service.events.EventService.schedule(context)
    }
}

class RpicoreApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this).also { it.start() }
        INSTANCE = this
    }

    companion object {
        lateinit var INSTANCE: RpicoreApp
            private set
        val graph: AppGraph get() = INSTANCE.graph
    }
}
