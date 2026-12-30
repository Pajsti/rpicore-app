package cz.rpicore.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SetMeal
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Memory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.data.ConnState
import cz.rpicore.app.core.net.EndpointId

@Composable
fun HomeScreen(go: (String) -> Unit) {
    val g = LocalGraph.current
    PollStatus(10_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val conn by g.server.conn.collectAsStateWithLifecycle()
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    ListScreen {
        item { Header("RPIcore") }
        item {
            val via = ep.active?.let { if (it == EndpointId.PHONE) "přes telefon" else it.label.lowercase() }
            val txt = when (val c = conn) {
                ConnState.Online -> "${raw(s?.host?.hostname ?: "Pi")} · $via"
                is ConnState.Offline -> c.message
                ConnState.Idle -> if (ep.anyConfigured) "Připojuji…" else "Nastav server v Nastavení"
            }
            Text(txt, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                color = if (conn is ConnState.Offline) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        s?.climate?.takeIf { it.hasData }?.let { c ->
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    Text("${fmt1(c.temperature)} °C", style = MaterialTheme.typography.titleMedium)
                    c.humidity?.let { Text("${fmt0(it)} %", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary) }
                }
            }
        }
        // Dokud se nenačte stav, jsou tu všechny obrazovky, pak jen ty, na které má zařízení právo.
        fun sees(module: String) = s?.sees(module) != false
        val m = s?.media
        if (sees("media")) item {
            NavButton("Média", Icons.Default.MusicNote, m?.takeIf { it.active }?.let { m -> raw(listOf(m.title, m.artist).filter(String::isNotBlank).joinToString(" – ")).ifEmpty { null } }) { go("media") }
        }
        if (sees("fishfeeder")) item {
            val f = s?.feeder
            NavButton("Krmítko", WearIcons.Fish, when {
                f == null -> null
                f.feeding -> "Krmí se…"
                f.nextFeed != null -> "Další " + fmtWhen(f.nextFeed)
                else -> null
            }) { go("feeder") }
        }
        if (sees("camera")) item { NavButton("Kamera", Icons.Default.Videocam, s?.module("camera")?.status?.label) { go("camera") } }
        item { NavButton("Klima", Icons.Default.Thermostat, s?.climate?.pressureSea?.let { "${fmt0(it)} hPa" }) { go("climate") } }
        item { NavButton("WLED", Icons.Default.Lightbulb) { go("wled") } }
        val modules = s?.let { st -> st.modules.values.filter { st.sees(it.name) } }
        if (modules?.isEmpty() != true) item {
            NavButton("Moduly", Icons.Default.Widgets, modules?.let { "${it.count { m -> m.status == cz.rpicore.app.core.model.ModStatus.RUNNING }}/${it.size} běží" }) { go("modules") }
        }
        item { NavButton("Systém", Icons.Default.Memory, s?.stats?.let { "CPU ${fmt0(it.cpuPercent)} % · ${fmt0(it.cpuTemp)} °C" }) { go("system") } }
        item { NavButton("Nastavení", Icons.Default.Settings) { go("settings") } }
    }
}
