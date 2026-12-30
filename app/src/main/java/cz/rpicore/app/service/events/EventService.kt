package cz.rpicore.app.service.events

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.IBinder
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.rpicore.app.RpicoreApp
import cz.rpicore.app.core.data.ClientEvent
import cz.rpicore.app.core.data.ConnState
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.objects
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.Redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Foreground služba typu `specialUse` (NOTIFICATIONS §5.2): drží jedno spojení k aktivnímu endpointu
 * (SSE po S-1, jinak polling) a předává události [Notifier]u. Běží jen při zapnutých oznámeních.
 */
class EventService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val g get() = RpicoreApp.graph
    private var lease: java.io.Closeable? = null
    private var leaseInterval = 0L
    private var started = false
    @Volatile private var closed = false
    @Volatile private var sseActive = false
    private lateinit var motionPoll: MotionPoll
    @Volatile private var recordingSince: Long? = null
    private var offlineSince: Long? = null
    private var outageNotified = false
    private var authNotified = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            startForeground(Notifier.ID_SERVICE, g.notifier.serviceNotification("Připojuji…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            Redact.w(TAG, "startForeground failed", e); stopSelf(); return START_NOT_STICKY
        }
        // Režim bez trvalého oznámení (startForegroundService už ale vyžadoval startForeground výše).
        if (!g.settings.current.eventServiceEnabled) { stopSelf(); return START_NOT_STICKY }
        if (!started) { started = true; run() }
        return START_STICKY
    }

    @Synchronized
    private fun setLease(ms: Long) {
        if (closed || ms == leaseInterval) return
        lease?.close(); lease = g.server.lease(ms); leaseInterval = ms
    }

    private fun run() {
        motionPoll = MotionPoll(g.eventStore.motionCount)
        g.eventStore.outageSince?.let { offlineSince = it; outageNotified = true }
        g.notifier.policy.preloadSeen(g.eventStore.keys)
        val base = g.settings.current.pollIntervalSec * 1000L
        setLease(base)

        // 1) Události ze stavu (polling F-1) + Live Update krmení
        scope.launch {
            g.server.events.collect { ev ->
                when (ev) {
                    is ClientEvent.ServerRestarted -> g.notifier.handle(RpiEvent("restart:${ev.hostname}:${System.currentTimeMillis() / 60_000}",
                        "client.server_restarted", Category.SERVER, false, "RPIcore se restartoval", raw(ev.hostname)))
                    is ClientEvent.Status -> onStatus(ev.status, ev.previous)
                }
            }
        }
        // 2) Výpadek / obnovení / nutné přihlášení (NOTIFICATIONS §4.3)
        scope.launch { g.server.conn.collect { onConn(it) } }
        // 3) Přepnutí endpointu
        scope.launch {
            var prev: cz.rpicore.app.core.net.EndpointId? = null
            g.endpoints.state.map { it.active }.distinctUntilChanged().collect { a ->
                if (prev != null && a != null && a != prev) g.notifier.handle(RpiEvent("ep:$a:${System.currentTimeMillis()}", "client.endpoint",
                    Category.ENDPOINT, false, "Připojeno přes ${via(a)}", "Aplikace přepnula adresu serveru"))
                if (a != null) prev = a
                updateServiceText()
            }
        }
        // 4) Kamera (pohyb + nahrávání) – jen když to dává smysl
        scope.launch { cameraLoop() }
        // 5) S-1 SSE, pokud ho server má
        scope.launch { sseWatch() }
        // 6) Reakce na změnu nastavení
        scope.launch {
            g.settings.flow.map { Triple(it.notificationsEnabled && it.eventServiceEnabled, it.pollIntervalSec, 0) }.distinctUntilChanged().collect { (en, _, _) ->
                if (!en) stopSelf() else if (!fastMode) setLease(idleLease())
            }
        }
    }

    @Volatile private var fastMode = false

    /** Push (S-1) → stav jen dorovnávat (5 min); bez push polling podle nastavení. */
    private fun idleLease() = if (sseActive) PUSH_RESYNC_MS else g.settings.current.pollIntervalSec * 1000L

    private fun onStatus(s: Status, prev: Status?) {
        if (closed) return
        // Krmení: rychlejší polling během krmení kvůli průběhu, Live Update.
        val feeding = s.feeder?.feeding == true
        if (feeding) g.notifier.showFeeding(s.feeder!!) else g.notifier.clearFeeding()
        fastMode = feeding
        setLease(if (feeding) 2_000L else idleLease())
        if (!sseActive) StatusDiff.events(prev, s).forEach { g.notifier.handle(it) }
        s.feeder?.let { g.eventStore.setCursor(lastFeedTs = it.lastFeed?.ts.orEmpty()) }
        updateServiceText()
    }

    private fun via(id: EndpointId) = if (id == EndpointId.LOCAL) "lokální adresu" else "Tailscale"

    private fun onConn(c: ConnState) {
        val now = System.currentTimeMillis()
        when (c) {
            is ConnState.Online -> {
                if (outageNotified) g.notifier.handle(RpiEvent("up:$now", "client.server_up", Category.SERVER, false,
                    "RPIcore je opět dostupný", g.endpoints.state.value.active?.let { "Přes ${via(it)}" } ?: ""))
                offlineSince = null; outageNotified = false; authNotified = false
                g.eventStore.setOutage(null)
                getSystemService(NotificationManager::class.java).cancel("down".hashCode())
            }
            is ConnState.Offline -> {
                if (c.auth && !authNotified) {
                    authNotified = true
                    g.notifier.handle(RpiEvent("auth:$now", "client.need_login", Category.SERVER, true, "Nutné přihlášení k RPIcore", c.message, mergeGroup = "auth"))
                }
                val since = offlineSince ?: now.also { offlineSince = it }
                scope.launch {
                    delay(OUTAGE_MS)
                    if (offlineSince == since && !outageNotified && g.server.conn.value is ConnState.Offline) {
                        outageNotified = true
                        g.eventStore.setOutage(since)
                        // Jestli krmení a nahrávání ještě běží, se neví – po obnovení se oznámení vrátí samo.
                        g.notifier.clearFeeding(); clearRecording()
                        g.notifier.handle(outageEvent(since, (g.server.conn.value as? ConnState.Offline)?.message ?: "", System.currentTimeMillis()))
                    }
                }
            }
            ConnState.Idle -> Unit
        }
        updateServiceText()
    }

    private fun clearRecording() { recordingSince = null; g.notifier.clearRecording() }

    private suspend fun cameraLoop() {
        while (scope.isActive) {
            val s = g.server.status.value
            val st = g.settings.current
            val wantMotion = NotificationPolicy.isEnabled(Category.MOTION, st) && !sseActive
            val wantRec = NotificationPolicy.isEnabled(Category.CLIP, st)
            if (s != null && s.running("camera") && s.can(Perm.VIEW_STREAM, "read:camera") && (wantMotion || wantRec)) {
                try {
                    val info = g.api.cameraStatus()
                    val count = info["motion_count"].int
                    if (count != null) {
                        motionPoll.next(count, sseActive, s.host.hostname, System.currentTimeMillis())?.let { ev ->
                            g.notifier.handle(ev, latestSnapshot())
                        }
                        g.eventStore.setCursor(motionCount = count)
                    }
                    val rec = wantRec && info["is_recording"].bool == true
                    if (rec && recordingSince == null) System.currentTimeMillis().let { recordingSince = it; g.notifier.showRecording(it) }
                    if (!rec && recordingSince != null) clearRecording()
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Redact.d(TAG, "camera poll: ${e.message}") }
            } else if (s != null && recordingSince != null) clearRecording() // kamera se zastavila nebo se klipy hlásit nemají
            delay(if (sseActive) 60_000L else maxOf(10_000L, st.pollIntervalSec * 1000L / 2))
        }
    }

    private suspend fun serverImage(path: String) = runCatching {
        val bytes = g.client.bytes(g.api.downloadPath(path, true))
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
    }.getOrNull()

    /** Nejnovější snímek (server ho při pohybu ukládá sám; S-5 by dodalo přesný název). */
    private suspend fun latestSnapshot() = runCatching {
        if (g.server.status.value?.can(Perm.FILES_VIEW) != true) return@runCatching null
        val f = g.api.files("snapshots")["files"].objects().firstOrNull() ?: return@runCatching null
        val bytes = g.client.bytes(g.api.downloadPath(f["path"].str ?: return@runCatching null, true))
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
    }.getOrNull()

    /** Stream patří k jedné adrese. Po přepnutí nebo změně serveru se naváže znovu, jinak by dál poslouchal ten předchozí. */
    private suspend fun sseWatch() =
        g.endpoints.state.map { s -> s.active?.let { s.configs[it]?.base } }.distinctUntilChanged().collectLatest { base ->
            if (base != null) try { sseLoop() } finally { if (!closed) sseEnded() }
        }

    private fun sseEnded() {
        if (!sseActive) return
        sseActive = false; _push.value = null; if (!fastMode) setLease(idleLease()); updateServiceText()
    }

    private suspend fun sseLoop() {
        // Události mají místní čas Pi a jeho pásmo přijde až se stavem.
        withTimeoutOrNull(10_000) { g.server.status.first { it != null } }
        var backoff = 1_000L
        while (scope.isActive) {
            val host = g.server.status.value?.host?.hostname.orEmpty()
            try {
                sse.run(g.eventStore.lastEventId, onOpen = {
                    // Dřív se push počítal za aktivní až s první událostí → v klidu oznámení tvrdilo „kontrola á 120 s“.
                    if (!sseActive) { sseActive = true; _push.value = true; Redact.d(TAG, "S-1 SSE aktivní"); if (!fastMode) setLease(idleLease()); updateServiceText() }
                    motionPoll.pushed()
                    backoff = 1_000L
                }) { m ->
                    val last = g.eventStore.lastEventId
                    if (m.id != null && last != null && m.id < last) {
                        // ID se vynulovalo → server se restartoval; resync zajistí polling.
                        g.server.refreshSoon()
                    }
                    m.id?.let { g.eventStore.setCursor(lastEventId = it) }
                    SseEventSource.map(m, host, System.currentTimeMillis())?.takeUnless(motionPoll::alreadyReported)?.let { ev ->
                        val image = ev.imagePath?.let { serverImage(it) }
                        currentCoroutineContext().ensureActive()
                        g.notifier.handle(ev, image)
                    }
                    if (m.event.startsWith("fishfeeder.") || m.event.startsWith("module.")) g.server.refreshSoon()
                }
            } catch (e: CancellationException) { throw e
            } catch (e: SseEventSource.Unsupported) {
                sseActive = false; _push.value = false; setLease(idleLease()); updateServiceText()
                delay(30 * 60_000L) // zkusit znovu za 30 min (server mohl být aktualizován)
                continue
            } catch (e: RpiError) { Redact.d(TAG, "sse: ${e.message}")
            } catch (e: Exception) { Redact.d(TAG, "sse: ${e.javaClass.simpleName}") }
            sseEnded()
            delay(backoff + (0..500).random())
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private val sse by lazy { SseEventSource(g.client) }

    private fun intervalText(ms: Long): String {
        val s = ms / 1000
        return if (s >= 60 && s % 60 == 0L) "${s / 60} min" else "$s s"
    }

    @Synchronized
    private fun updateServiceText() {
        if (closed) return // oznámení zrušené služby by už nikdo neodstranil
        val ep = g.endpoints.state.value.active
        val text = when (val c = g.server.conn.value) {
            is ConnState.Offline -> "Offline – opakuji (${c.message})"
            else -> if (ep != null) "Připojeno (${ep.label})" + (if (sseActive) " · push ze serveru" else " · kontrola každých ${intervalText(leaseInterval)}") else "Hledám server…"
        }
        getSystemService(NotificationManager::class.java).notify(Notifier.ID_SERVICE, g.notifier.serviceNotification(text))
    }

    override fun onDestroy() {
        scope.cancel()
        // Rozběhnutá korutina ještě chvíli dobíhá; novou kontrolu serveru ani oznámení už založit nesmí.
        synchronized(this) { closed = true; lease?.close(); lease = null }
        _push.value = null
        g.eventStore.setOutage(null) // vypnuté hlídání; ukončení systémem sem nedojde
        g.notifier.clearFeeding(); g.notifier.clearRecording()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EventService"
        private const val ACTION_STOP = "stop"
        private const val OUTAGE_MS = 60_000L
        private const val PUSH_RESYNC_MS = 300_000L

        /** Okamžité události ze serveru: true = chodí, false = server je neumí, null = neví se (služba neběží, server neodpovídá). */
        val push: StateFlow<Boolean?> get() = _push.asStateFlow()
        private val _push = MutableStateFlow<Boolean?>(null)

        /** Start z popředí (UI) nebo po bootu. Vrací false, pokud ho systém nedovolil. */
        fun start(ctx: Context): Boolean = if (!RpicoreApp.graph.settings.current.eventServiceEnabled) false else try {
            ctx.startForegroundService(Intent(ctx, EventService::class.java)); true
        } catch (e: ForegroundServiceStartNotAllowedException) { false
        } catch (e: IllegalStateException) { false }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, EventService::class.java)) }

        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("events-watchdog", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build())
        }

        fun unschedule(ctx: Context) { WorkManager.getInstance(ctx).cancelUniqueWork("events-watchdog") }
    }
}

/** Po bootu znovu spustit službu (specialUse z BOOT_COMPLETED je povolen). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val st = RpicoreApp.graph.settings.current
        if (st.notificationsEnabled && st.eventServiceEnabled) EventService.start(context)
    }
}

/**
 * Záložní síť (NOTIFICATIONS §5.3): každých 15 min zkusí službu obnovit; když to systém nedovolí,
 * provede aspoň jeden resync (status + pohyb) a oznámí rozdíly proti uloženému kurzoru.
 */
class WatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = RpicoreApp.graph
        if (!g.settings.current.notificationsEnabled) return Result.success()
        if (g.settings.current.eventServiceEnabled && EventService.start(applicationContext)) return Result.success()
        runCatching {
            val s = g.server.refresh() ?: return Result.success()
            g.notifier.policy.preloadSeen(g.eventStore.keys)
            val lf = s.feeder?.lastFeed
            val seen = g.eventStore.lastFeedTs
            if (lf != null && seen != null && lf.ts != seen) {
                g.notifier.handle(RpiEvent("feed:${s.host.hostname}:${lf.ts}", "fishfeeder.fed", Category.FEEDER, lf.result != "ok",
                    if (lf.result == "ok") "Nakrmeno" else "Krmení: ${lf.result}", "Zdroj: ${lf.source}", "fishfeeder"))
            }
            // I bez krmení („“), aby se ohlásilo hned to první.
            if (s.feeder != null) g.eventStore.setCursor(lastFeedTs = lf?.ts.orEmpty())
            if (s.running("camera") && s.can(Perm.VIEW_STREAM, "read:camera")) {
                g.api.cameraStatus()["motion_count"].int?.let { c ->
                    StatusDiff.motion(g.eventStore.motionCount, c, s.host.hostname, System.currentTimeMillis())?.let(g.notifier::handle)
                    g.eventStore.setCursor(motionCount = c)
                }
            }
        }
        return Result.success()
    }
}
