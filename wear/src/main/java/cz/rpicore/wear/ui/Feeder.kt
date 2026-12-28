package cz.rpicore.wear.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SetMeal
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SwitchButton
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.model.Perm
import kotlinx.coroutines.delay

@Composable
fun FeederScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val f = s?.feeder
    PollStatus(if (f?.feeding == true) 1_500 else 5_000)
    val actions = rememberActions()
    var ask by remember { mutableStateOf(false) }
    val can = s?.can(Perm.FEEDER) != false
    ListScreen {
        item { Header("Krmítko") }
        if (s != null && f == null) { item { Note(if (s!!.running("fishfeeder")) "Načítám…" else "Modul krmítka neběží") }; return@ListScreen }
        if (f == null) { item { Spinner() }; return@ListScreen }
        item {
            Text(if (f.feeding) "Krmím… ${f.progress.first}/${f.progress.second}" else "Připraveno",
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                color = if (f.feeding) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        item { InfoRow("Další", f.nextFeed?.let { fmtWhen(it) } ?: "jen ručně") }
        item { InfoRow("Naposledy", f.lastFeed?.let { fmtWhen(it.ts) + if (it.result != "ok") " ✗" else "" } ?: "–") }
        if (f.todayTimes.isNotEmpty()) item { InfoRow("Dnes", f.todayTimes.joinToString(" ")) }
        if (!can) { item { Note("Nemáš oprávnění krmítka") }; return@ListScreen }
        item {
            if (f.feeding) ActionButton("Zastavit", Icons.Default.Stop, enabled = !actions.isBusy("stop"), primary = true) {
                actions.run("stop", "Zastaveno", onDone = { g.server.refreshSoon() }) { g.api.stopFeeding() }
            } else ActionButton("Nakrmit teď", WearIcons.Fish, enabled = !actions.isBusy("feed"), primary = true) { ask = true }
        }
        item {
            SwitchButton(checked = f.scheduleEnabled, modifier = Modifier.fillMaxWidth(), enabled = !actions.isBusy("sched"),
                onCheckedChange = { on ->
                    actions.run("sched", if (on) "Plán zapnut" else "Plán vypnut", onDone = { g.server.refreshSoon() }) {
                        // Kdo cyklus nikdy nenastavil, nemá v něm žádný den a server by plán odmítl.
                        g.api.setSchedule(f.feedTimes, on, f.scheduleMode, f.cycleDays.ifEmpty { listOf(f.feedTimes) }, false)
                    }
                },
                label = { Text("Automatický plán") },
                secondaryLabel = { Text(if (f.scheduleMode == "cycle") "cyklus" else f.feedTimes.joinToString(" ").ifBlank { "bez časů" }) })
        }
    }
    ConfirmDialog(ask, "Nakrmit teď?", "Spustí krmení mimo plán.", onDismiss = { ask = false }) {
        actions.run("feed", "Krmím", onDone = { delay(500); g.server.refreshSoon() }) { g.api.feedNow() }
    }
}
