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
import cz.rpicore.app.core.model.CamItem
import cz.rpicore.app.core.net.RpiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

/** Záznamy kamery v telefonu: kterou kvalitu stáhnout a kdy je smazat. */

private const val LOW = "#low"

/** Je záznam v telefonu? Stažená původní kvalita poslouží i tam, kde by se jinak stahovala menší. */
fun AppGraph.hasClip(c: CamItem, low: Boolean) = clips.has(c.path, c.size) || low && clips.has(c.path + LOW, c.size)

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

/** Čtvrt hodiny po odchodu z aplikace smaže stažené záznamy; návrat do aplikace to zruší. */
class ClipCleanup(private val g: AppGraph) : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) { WorkManager.getInstance(g.context).cancelUniqueWork(NAME) }

    override fun onStop(owner: LifecycleOwner) {
        g.scope.launch(Dispatchers.IO) {
            if (!g.clips.isEmpty()) WorkManager.getInstance(g.context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<Work>().setInitialDelay(KEEP_MIN, TimeUnit.MINUTES).build())
        }
    }

    class Work(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
        override fun doWork(): Result {
            if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) RpicoreApp.graph.clips.clear()
            return Result.success()
        }
    }

    companion object {
        const val KEEP_MIN = 15L
        private const val NAME = "clips-cleanup"
    }
}
