package cz.rpicore.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

private fun trend(v: Double?, unit: String, dec: Boolean = true): String? = v?.let {
    val a = if (dec) fmt1(kotlin.math.abs(it)) else fmt0(kotlin.math.abs(it))
    (if (it > 0.05) "↑ " else if (it < -0.05) "↓ " else "→ ") + a + " " + unit + "/h"
}

@Composable
fun ClimateScreen() {
    val g = LocalGraph.current
    PollStatus(15_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val c = s?.climate
    ListScreen {
        item { Header("Klima") }
        if (s == null) { item { Spinner() }; return@ListScreen }
        if (c == null) { item { Note("Čidlo klimatu je vypnuté (modul utility)") }; return@ListScreen }
        if (!c.hasData) { item { Note(c.error ?: "Čekám na první měření…") }; return@ListScreen }
        item {
            Text("${fmt1(c.temperature)} °C", style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        trend(c.trendT, "°C")?.let { item { Note(it) } }
        c.humidity?.let { h -> item { InfoRow("Vlhkost", "${fmt0(h)} %") } }
        trend(c.trendH, "%", dec = false)?.let { if (c.humidity != null) item { Note(it) } }
        c.pressureSea?.let { item { InfoRow("Tlak (moře)", "${fmt0(it)} hPa") } }
        c.pressure?.let { item { InfoRow("Tlak (stanice)", "${fmt0(it)} hPa") } }
        trend(c.trendP, "hPa")?.let { item { Note(it) } }
        if (c.tempMin != null && c.tempMax != null) item { InfoRow("Min / max", "${fmt1(c.tempMin)} / ${fmt1(c.tempMax)} °C") }
        if (c.stale || c.error != null) item { Text(c.error ?: "Data jsou stará", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        c.model?.let { item { Note(it) } }
    }
}
