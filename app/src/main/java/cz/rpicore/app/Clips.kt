package cz.rpicore.app

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import cz.rpicore.app.core.media.ClipQueue
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.net.RpiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

/** Záznamy kamery v telefonu: kterou kvalitu stáhnout a kdy je smazat. */

private const val LOW = "#low"

/** Záznam a jestli ho stáhnout v menší kvalitě. */
data class ClipKey(val item: CamItem, val low: Boolean)

/** Fronta stahování pro přehrávač: nejdřív to, na co se někdo dívá. Stažená původní kvalita poslouží i místo menší. */
fun AppGraph.clipQueue() = ClipQueue<ClipKey>(scope,
    there = { (c, low) -> clips.find(c.path, c.size) ?: if (low) clips.find(c.path + LOW, c.size) else null },
    fetch = { (c, low), to, watched ->
        suspend fun load(small: Boolean) = clips.load(if (small) c.path + LOW else c.path, c.size, to) { client.download(api.downloadPath(c.path, true, small), it) }
        // když menší kvalitu server připravit neumí a někdo se dívá, stáhne se původní
        try { load(low) } catch (e: RpiError.Timeout) { if (low && watched()) load(false) else throw e }
    })

/** [orFull]: když menší kvalitu server připravit neumí, stáhne se původní. */
suspend fun AppGraph.loadClip(c: CamItem, low: Boolean, orFull: Boolean = false): File {
    suspend fun load(small: Boolean) = clips.load(if (small) c.path + LOW else c.path, c.size) { client.download(api.downloadPath(c.path, true, small), it) }
    val small = low && !clips.has(c.path, c.size)
    return try { load(small) } catch (e: RpiError.Timeout) { if (small && orFull) load(false) else throw e }
}

/** Záznam zavřen: čas do smazání běží od teď. */
fun AppGraph.leaveClip(c: CamItem) {
    scope.launch(Dispatchers.IO) { clips.touch(c.path, c.size); clips.touch(c.path + LOW, c.size); clips.prune() }
}

/** Čtvrt hodiny po odchodu z aplikace smaže stažené záznamy (sdílené o něco později); návrat do aplikace to zruší. */
class ClipCleanup(private val g: AppGraph) : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) { WorkManager.getInstance(g.context).cancelUniqueWork(NAME) }

    override fun onStop(owner: LifecycleOwner) {
        g.scope.launch(Dispatchers.IO) {
            if (!g.clips.isEmpty() || !g.exports.isEmpty()) schedule(g.context, KEEP_MIN)
        }
    }

    class Work(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result {
            if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return Result.success()
            RpicoreApp.graph.clips.clear()
            if (RpicoreApp.graph.exports.prune()) schedule(applicationContext, Exports.KEEP_MIN)
            return Result.success()
        }
    }

    companion object {
        const val KEEP_MIN = 15L
        private const val NAME = "clips-cleanup"

        private fun schedule(ctx: Context, minutes: Long) {
            WorkManager.getInstance(ctx).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<Work>().setInitialDelay(minutes, TimeUnit.MINUTES).build())
        }
    }
}
