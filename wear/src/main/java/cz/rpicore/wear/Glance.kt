package cz.rpicore.wear

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import cz.rpicore.app.core.model.Status
import cz.rpicore.wear.complication.ClimateComplicationService
import cz.rpicore.wear.complication.FeedComplicationService
import cz.rpicore.wear.tile.RpicoreTileService
import kotlinx.coroutines.withTimeoutOrNull

/** Společné pro dlaždici a komplikace: čerstvý stav (nebo poslední známý) a otevření appky. */
object Glance {
    suspend fun status(g: WatchGraph): Status? =
        withTimeoutOrNull(12_000) { runCatching { g.server.refresh() }.getOrNull() } ?: g.server.status.value

    fun open(ctx: Context, screen: String? = null): PendingIntent =
        PendingIntent.getActivity(ctx, screen.hashCode(), Intent(ctx, MainActivity::class.java)
            .apply { screen?.let { putExtra(MainActivity.EXTRA_SCREEN, it) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private var lastPush = 0L

    /** Appka má nová data → obnovit dlaždici a komplikace (nejvýš jednou za minutu). */
    fun push(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPush < 60_000) return
        lastPush = now
        runCatching { TileService.getUpdater(ctx).requestUpdate(RpicoreTileService::class.java) }
        for (c in listOf(ClimateComplicationService::class.java, FeedComplicationService::class.java)) {
            runCatching { ComplicationDataSourceUpdateRequester.create(ctx, ComponentName(ctx, c)).requestUpdateAll() }
        }
    }
}
