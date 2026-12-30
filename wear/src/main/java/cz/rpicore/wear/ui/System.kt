package cz.rpicore.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Build
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.str
import androidx.wear.compose.material3.SwitchButton
import cz.rpicore.app.core.json.bool
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import cz.rpicore.wear.ui.i18n.Text
import androidx.compose.ui.text.style.TextOverflow
import cz.rpicore.app.core.json.strings
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.stripAnsi
import cz.rpicore.app.core.model.ModStatus
import cz.rpicore.app.core.model.Modules
import cz.rpicore.app.core.model.Perm
import kotlinx.coroutines.delay

/** Potvrzovaná akce napájení / služby. */
private data class Power(val key: String, val title: String, val text: String, val done: String, val run: suspend (cz.rpicore.wear.WatchGraph) -> Any?)

private val POWER = listOf(
    Power("restart", "Restartovat RPIcore?", "Služba bude asi 30 s nedostupná.", "Restartuji") { it.api.server("restart") },
    Power("stop", "Zastavit RPIcore?", "systemd ji do 10 s znovu spustí.", "Zastavuji") { it.api.server("shutdown") },
    Power("reboot", "Restartovat Raspberry Pi?", "RPi bude asi minutu nedostupné.", "RPi se restartuje") { it.api.system("reboot") },
    Power("poweroff", "Vypnout Raspberry Pi?", "Zapnout půjde jen fyzicky (odpojením napájení).", "RPi se vypíná") { it.api.system("poweroff") },
)

@Composable
fun SystemScreen(go: (String) -> Unit) {
    val g = LocalGraph.current
    PollStatus(5_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    var ask by remember { mutableStateOf<Power?>(null) }
    val system = s?.can(Perm.SYSTEM) == true
    val fan = rememberLoad("fan", system) { if (system) g.api.system("fan") else null }
    ListScreen {
        item { Header(s?.host?.hostname?.let { raw(it) } ?: "Systém") }
        val st = s ?: run { item { Spinner() }; return@ListScreen }
        item { InfoRow("CPU", "${fmt0(st.stats.cpuPercent)} %") }
        item { InfoRow("Teplota", "${fmt1(st.stats.cpuTemp?.takeIf { it > 0 })} °C") }
        item { InfoRow("RAM", "${fmt0(st.stats.ramPercent)} %") }
        item { InfoRow("Disk", "${fmt0(st.stats.diskPercent)} % · ${fmt1(st.stats.diskFreeGb)} GB") }
        item { InfoRow("Běží", uptime(st.host.uptimeS)) }
        if (st.host.ip.isNotBlank()) item { InfoRow("IP", st.host.ip) }
        if (st.advice.stressed) item { Note("Pi je přetížené: " + st.advice.reasons.joinToString(", ")) }
        if (system) item {
            val on = fan.data?.get("on").bool == true
            SwitchButton(checked = on, enabled = fan.data != null && !actions.isBusy("fan"), modifier = Modifier.fillMaxWidth(),
                onCheckedChange = { v -> actions.run("fan", "Ventilátor " + if (v) "zapnut" else "vypnut", onDone = { fan.reload() }) { g.api.system(if (v) "fan_on" else "fan_off") } },
                icon = { Icon(Icons.Default.Air, null) },
                label = { Text("Ventilátor") },
                secondaryLabel = { Text(when { fan.data != null -> if (on) "zapnutý" else "vypnutý · nad 50 °C sám"; fan.error != null -> "rpifan nedostupný"; else -> "…" }) })
        }
        if (system || st.sees("network")) item { NavButton("Síť", Icons.Default.Lan, "Tailscale · Wake-on-LAN") { go("network") } }
        if (system) item { NavButton("USB / DAC", Icons.Default.Usb, "Stav a oprava zvukovky") { go("usb") } }
        if (st.can(Perm.LOGS)) item { NavButton("Logy", Icons.AutoMirrored.Filled.Article) { go("logs") } }
        if (system) {
            item { Header("Napájení") }
            item { ActionButton("Restart služby", Icons.Default.RestartAlt, enabled = !actions.isBusy("power")) { ask = POWER[0] } }
            item { ActionButton("Zastavit službu", Icons.Default.Stop, enabled = !actions.isBusy("power")) { ask = POWER[1] } }
            item { ActionButton("Restart RPi", Icons.Default.Refresh, enabled = !actions.isBusy("power")) { ask = POWER[2] } }
            item { ActionButton("Vypnout RPi", Icons.Default.PowerSettingsNew, enabled = !actions.isBusy("power")) { ask = POWER[3] } }
        }
    }
    val a = ask
    ConfirmDialog(a != null, a?.title.orEmpty(), a?.text, onDismiss = { ask = null }) {
        if (a != null) actions.run("power", a.done, onDone = { delay(20_000); g.server.refreshSoon() }) { a.run(g) }
    }
}

@Composable
fun ModulesScreen() {
    val g = LocalGraph.current
    PollStatus(5_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    var restart by remember { mutableStateOf<String?>(null) }
    ListScreen {
        item { Header("Moduly") }
        val st = s ?: run { item { Spinner() }; return@ListScreen }
        val seen = st.modules.values.filter { st.sees(it.name) }.sortedWith(compareBy(Modules.byTitle) { it.name })
        if (seen.any { st.can("modules:${it.name}") }) item { Note("Klepnutí = start/stop, podržení = restart") }
        seen.forEach { m ->
            val running = m.status == ModStatus.RUNNING
            // webui obsluhuje i tyhle hodinky – vypnout by se dalo jen jednou.
            val locked = !st.can("modules:${m.name}") || m.name == "webui" || actions.isBusy("m:${m.name}")
            item {
                Button(onClick = {
                    actions.run("m:${m.name}", "${Modules.title(m.name)}: " + if (running) "zastaveno" else "spuštěno", onDone = { g.server.refreshSoon() }) {
                        g.api.module(if (running) "stop" else "start", m.name)
                    }
                }, onLongClick = if (locked) null else ({ restart = m.name }), onLongClickLabel = "Restartovat",
                    enabled = !locked, modifier = Modifier.fillMaxWidth(),
                    colors = if (running) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.outlinedButtonColors(),
                    secondaryLabel = { Text(m.status.label, color = when (m.status) {
                        ModStatus.RUNNING -> MaterialTheme.colorScheme.primary
                        ModStatus.ERROR -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }) },
                    label = { Text(Modules.title(m.name), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
    }
    val r = restart
    ConfirmDialog(r != null, "Restartovat ${Modules.title(r.orEmpty())}?", onDismiss = { restart = null }) {
        if (r != null) actions.run("m:$r", "${Modules.title(r)}: restartováno", onDone = { g.server.refreshSoon() }) { g.api.module("restart", r) }
    }
}

@Composable
fun LogsScreen() {
    val g = LocalGraph.current
    val logs = rememberLoad("logs") { g.api.logs(60)["lines"].strings().map { it.stripAnsi() }.reversed() }
    ListScreen {
        item { Header("Logy") }
        when {
            logs.data == null && logs.error != null -> item { ErrorBox(logs.error) { logs.reload() } }
            logs.data == null -> item { Spinner() }
        }
        logs.data.orEmpty().forEach { line ->
            item { androidx.wear.compose.material3.Text(line, fontSize = 11.sp, lineHeight = 13.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp)) }
        }
    }
}

/** USB zvukovka (DAC): stav, oprava bez restartu, případně restart RPi (s potvrzením). */
@Composable
fun UsbScreen() {
    val g = LocalGraph.current
    val actions = rememberActions()
    val usb = rememberLoad("usb") { g.api.system("usb") }
    var askReboot by remember { mutableStateOf(false) }
    val state = usb.data?.get("state").str
    ListScreen {
        item { Header("USB / DAC") }
        when {
            usb.data == null && usb.error != null -> item { ErrorBox(usb.error) { usb.reload() } }
            usb.data == null || usb.loading -> item { Spinner() }
            else -> {
                item { Note(when (state) {
                    "ok" -> "DAC je připojený a funguje."
                    "card_missing" -> "DAC je na USB, ale chybí zvuková karta."
                    "no_device" -> "Na USB není DAC. Přepoj konektor jedním pevným zasunutím, pak zkontroluj znovu."
                    else -> usb.data["text"].str?.lines()?.lastOrNull { it.isNotBlank() }?.let { raw(it) } ?: "Neznámý stav"
                }) }
                if (state == "card_missing") item {
                    ActionButton("Opravit", Icons.Default.Build, primary = true, enabled = !actions.isBusy("usb"), secondary = "bez restartu") {
                        actions.run("usb", "Hotovo", onDone = { usb.reload() }) {
                            if (g.api.system("usb_reset")["fixed"].bool != true) throw IllegalStateException("Nepomohlo – přepoj konektor")
                        }
                    }
                }
                if (state == "no_device") item {
                    ActionButton("Restart RPi", Icons.Default.Refresh, enabled = !actions.isBusy("usb"), secondary = "oživí USB port") { askReboot = true }
                }
            }
        }
        item { ActionButton("Zkontrolovat", Icons.Default.Refresh, enabled = !usb.loading) { usb.reload() } }
    }
    ConfirmDialog(askReboot, "Restartovat RPi?", "Asi minutu bude nedostupné.", onDismiss = { askReboot = false }) {
        actions.run("usb", "RPi se restartuje") { g.api.system("reboot") }
    }
}
