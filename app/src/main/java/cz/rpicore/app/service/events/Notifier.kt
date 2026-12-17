package cz.rpicore.app.service.events

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import cz.rpicore.app.AppGraph
import cz.rpicore.app.MainActivity
import cz.rpicore.app.R
import cz.rpicore.app.RpicoreApp
import cz.rpicore.app.core.model.FeederState
import cz.rpicore.app.core.net.Redact
import kotlinx.coroutines.launch

/** Kanály a stavba oznámení (NOTIFICATIONS §4.2, §7, §8). */
class Notifier(private val ctx: Context, private val graph: AppGraph) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    val policy = NotificationPolicy()

    fun createChannels() {
        val chans = listOf(
            NotificationChannel(CH_SERVICE, T("Připojení k RPIcore"), NotificationManager.IMPORTANCE_MIN).apply {
                description = "Tichá trvalá notifikace služby, která hlídá události"; setShowBadge(false)
            },
            NotificationChannel(CH_IMPORTANT, T("Důležité události"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Pohyb kamery, chyba modulu, chyba krmení, přehřátí"; lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
            NotificationChannel(CH_INFO, T("Informace"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Nakrmeno, klip uložen, disk připojen…"; lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
            NotificationChannel(CH_LIVE, T("Probíhající akce"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Krmení a nahrávání v reálném čase (Live Updates)"; setSound(null, null); enableVibration(false)
            },
            NotificationChannel(CH_SERVER, T("Stav serveru"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Výpadek a obnovení serveru, nutné přihlášení"
            },
        )
        nm.createNotificationChannels(chans)
        // Kanál přehrávání spravuje Media3 (DefaultMediaNotificationProvider).
    }

    fun canPost(): Boolean = ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
        nm.areNotificationsEnabled()

    /** Zpracuje událost: politika → historie → oznámení. */
    fun handle(e: RpiEvent, image: Bitmap? = null) {
        val d = policy.decide(e, graph.settings.current)
        when (d) {
            is Decision.Suppress -> { if (d.keepInHistory) graph.eventStore.add(e, false, d.reason) }
            is Decision.Show -> {
                graph.eventStore.add(e, canPost(), if (canPost()) null else "bez oprávnění")
                if (canPost()) post(e, d.count, image)
            }
        }
        Redact.d("Notifier", "${e.type} → $d")
    }

    private fun post(e: RpiEvent, count: Int, image: Bitmap?) {
        val channel = when {
            e.category == Category.SERVER || e.category == Category.ENDPOINT -> CH_SERVER
            e.important -> CH_IMPORTANT
            else -> CH_INFO
        }
        val id = (e.mergeGroup ?: e.key).hashCode()
        val title = if (count > 1) "${e.title} – ${count}×" else e.title
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_rpicore)
            .setContentTitle(T(title))
            .setContentText(T(e.text))
            .setStyle(if (image != null) Notification.BigPictureStyle().bigPicture(image) else Notification.BigTextStyle().bigText(T(e.text)))
            .setContentIntent(openIntent(e.deepLink ?: routeFor(e)))
            .setAutoCancel(true)
            .setWhen(e.tsMs).setShowWhen(true)
            .setGroup(GROUP)
            .setOnlyAlertOnce(count > 1)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_stat_rpicore)
                .setContentTitle(T("RPIcore")).setContentText(T(e.category.title)).build())
            .setCategory(if (e.important) Notification.CATEGORY_ALARM else Notification.CATEGORY_STATUS)
        when (e.category) {
            Category.MOTION -> {
                b.addAction(action(T("Živě"), openIntent("camera")))
                b.addAction(action(T("Ztlumit 1 h"), broadcast(ACTION_MUTE_MOTION, e.key)))
            }
            Category.MODULE_ERROR -> if (e.module != null) {
                b.addAction(Notification.Action.Builder(null, T("Restartovat modul"), broadcast(ACTION_RESTART_MODULE, e.module))
                    .setAuthenticationRequired(true).build())
                b.addAction(action(T("Logy"), openIntent("logs")))
            }
            Category.SERVER -> b.addAction(action(T("Otevřít"), openIntent("settings/servers")))
            else -> Unit
        }
        nm.notify(id, b.build())
        nm.notify(GROUP_ID, Notification.Builder(ctx, channel).setSmallIcon(R.drawable.ic_stat_rpicore)
            .setGroup(GROUP).setGroupSummary(true).setAutoCancel(true).setContentTitle(T("RPIcore")).build())
    }

    // ---------------------------------------------------------------- Live Updates (NOTIFICATIONS §8)

    fun showFeeding(f: FeederState) {
        if (!canPost() || !NotificationPolicy.isEnabled(Category.FEEDER, graph.settings.current) || !graph.settings.current.notificationsEnabled) return
        val (i, n) = f.progress
        val total = n.coerceAtLeast(1)
        val b = Notification.Builder(ctx, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_feed)
            .setContentTitle(T("Krmím rybičky"))
            .setContentText(T(if (n > 0) "Cyklus ${i.coerceAtLeast(1)} z $n" else "Probíhá…"))
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openIntent("feeder"))
            .setCategory(Notification.CATEGORY_PROGRESS)
            .addAction(action(T("Přerušit"), broadcast(ACTION_STOP_FEEDING, "")))
        if (Build.VERSION.SDK_INT >= 36) {
            b.setStyle(Notification.ProgressStyle()
                .setProgressSegments(List(total) { Notification.ProgressStyle.Segment(1) })
                .setProgress(i.coerceIn(0, total))
                .setStyledByProgress(true))
            if (promotedSupported) { b.setRequestPromotedOngoing(true); b.setShortCriticalText("$i/$total") }
        } else {
            b.setProgress(total, i.coerceIn(0, total), n == 0)
        }
        nm.notify(ID_FEEDING, b.build())
    }

    /** Live Updates (povýšená oznámení) jsou od Androidu 16 QPR2 (API 36.1). */
    private val promotedSupported get() = Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1

    fun clearFeeding() = nm.cancel(ID_FEEDING)

    fun showRecording(sinceMs: Long) {
        if (!canPost() || !NotificationPolicy.isEnabled(Category.CLIP, graph.settings.current) || !graph.settings.current.notificationsEnabled) return
        val b = Notification.Builder(ctx, CH_LIVE)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(T("Kamera nahrává"))
            .setContentText(T("Ruční nahrávání běží"))
            .setUsesChronometer(true).setWhen(sinceMs).setShowWhen(true)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openIntent("camera"))
            .addAction(action(T("Zastavit"), broadcast(ACTION_STOP_RECORDING, "")))
        if (promotedSupported) { b.setRequestPromotedOngoing(true); b.setShortCriticalText("REC") }
        nm.notify(ID_RECORDING, b.build())
    }

    fun clearRecording() = nm.cancel(ID_RECORDING)

    fun serviceNotification(text: String): Notification =
        Notification.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_rpicore)
            .setContentTitle(T("RPIcore hlídá události"))
            .setContentText(T(text))
            .setOngoing(true)
            .setContentIntent(openIntent("events"))
            .addAction(action(T("Pozastavit"), broadcast(ACTION_PAUSE_SERVICE, "")))
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun cancelAll() { nm.cancelAll() }

    // ---------------------------------------------------------------- pomocné

    private fun routeFor(e: RpiEvent) = when (e.category) {
        Category.MOTION, Category.CLIP, Category.CAMERA_MODE -> "camera"
        Category.FEEDER -> "feeder"
        Category.LOAD, Category.MODULE_STATE -> "overview"
        Category.MODULE_ERROR -> e.module?.let { "module/$it" } ?: "overview"
        else -> "events"
    }

    private fun action(title: String, pi: PendingIntent) = Notification.Action.Builder(null, title, pi).build()

    fun openIntent(route: String): PendingIntent = PendingIntent.getActivity(
        ctx, route.hashCode(),
        Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun broadcast(action: String, arg: String): PendingIntent = PendingIntent.getBroadcast(
        ctx, (action + arg).hashCode(),
        Intent(ctx, NotificationActionReceiver::class.java).setAction(action).putExtra("arg", arg),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CH_SERVICE = "service_conn"
        const val CH_IMPORTANT = "alert_important"
        const val CH_INFO = "info_events"
        const val CH_LIVE = "live_progress"
        const val CH_SERVER = "server_state"
        const val GROUP = "rpicore-alerts"
        const val GROUP_ID = 1
        const val ID_SERVICE = 2
        const val ID_FEEDING = 3
        const val ID_RECORDING = 4
        const val ACTION_MUTE_MOTION = "cz.rpicore.app.MUTE_MOTION"
        const val ACTION_RESTART_MODULE = "cz.rpicore.app.RESTART_MODULE"
        const val ACTION_STOP_FEEDING = "cz.rpicore.app.STOP_FEEDING"
        const val ACTION_STOP_RECORDING = "cz.rpicore.app.STOP_RECORDING"
        const val ACTION_PAUSE_SERVICE = "cz.rpicore.app.PAUSE_SERVICE"
    }
}

/** Akce z oznámení (exported=false, spouští je jen PendingIntent appky). Nakrmit se záměrně nenabízí. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val g = RpicoreApp.graph
        val arg = intent.getStringExtra("arg").orEmpty()
        val pending = goAsync()
        g.scope.launch {
            try {
                when (intent.action) {
                    Notifier.ACTION_MUTE_MOTION -> {
                        g.notifier.policy.muteCategory(Category.MOTION, System.currentTimeMillis() + 3_600_000)
                        context.getSystemService(NotificationManager::class.java).cancel(("motion").hashCode())
                    }
                    Notifier.ACTION_RESTART_MODULE -> runCatching { g.api.module("restart", arg) }
                    Notifier.ACTION_STOP_FEEDING -> runCatching { g.api.stopFeeding() }.onSuccess { g.server.refreshSoon() }
                    Notifier.ACTION_STOP_RECORDING -> runCatching { g.api.record(false) }.onSuccess { g.notifier.clearRecording() }
                    Notifier.ACTION_PAUSE_SERVICE -> {
                        g.settings.update { it.copy(notificationsEnabled = false) }
                        EventService.stop(context)
                    }
                }
            } finally { pending.finish() }
        }
    }
}

private fun T(s: CharSequence?): String = cz.rpicore.app.core.i18n.I18n.tr(s?.toString().orEmpty())
