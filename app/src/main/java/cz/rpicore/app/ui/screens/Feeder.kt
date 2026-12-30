package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.FeedRecord
import cz.rpicore.app.core.model.FeederState
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.PiTime
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.Checkbox
import cz.rpicore.app.ui.guard.InputChip
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeederScreen() {
    StatusLease(4_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    if (s?.sees("fishfeeder") == false) { LockedCard(Perm.FEEDER); return }
    ModuleHeader("fishfeeder", s, actions)
    val running = s?.running("fishfeeder") == true
    val canCfg = s?.can("read:fishfeeder") == true

    // Stav: při krmení každé 2 s (jako ffPoll), jinak stačí /api/status
    val live = rememberLoad(running, pollMs = 2_000, enabled = running) { FeederState.parse(g.api.feederState()) }
    val st = if (running) live.data ?: s?.feeder else null
    val cfg = rememberLoad("cfg", enabled = canCfg) { g.api.config("fishfeeder").obj }

    SectionCard {
        if (st == null) {
            Text("Krmítko neběží", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Spusť modul, aby fungovalo krmení podle plánu.", style = MaterialTheme.typography.bodySmall)
            return@SectionCard
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (st.feeding) "Krmím… cyklus ${st.progress.first}/${st.progress.second}" else "Připraveno",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            if (st.relayOn) Badge("relé ON", LocalSemantic.current.ok)
        }
        KeyValue("Další krmení", st.nextFeed?.let { fmtWhen(it) } ?: "jen ruční")
        st.cycleDay?.let { d -> KeyValue("Cyklus", "den ${d + 1} z ${st.cycleDays.size} · dnes " + if (st.todayTimes.isNotEmpty()) "${st.todayTimes.size}×" else "bez krmení") }
        KeyValue("Naposledy", st.lastFeed?.let { fmtWhen(it.ts) + " · " + if (it.result == "ok") it.source else it.result } ?: "—")
        KeyValue("Délka krmení", st.durationS?.let { fmt(it, 1, " s") } ?: "—")
        st.now?.let { KeyValue("Čas RPi", it.drop(11).take(5)) }
        if (st.feeding) {
            val started = st.feedStarted
            val pct = if (started != null && (st.durationS ?: 0.0) > 0) ((System.currentTimeMillis() / 1000.0 - started) / st.durationS!!).coerceIn(0.0, 1.0) else null
            if (pct != null) LinearProgressIndicator(progress = { pct.toFloat() }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        FeedButton(st.feeding, actions)
    }

    val c = cfg.data
    if (st == null && c == null) { if (cfg.loading) Loading(); return }
    key(st != null, c != null) { ScheduleCard(st, c, running, actions); CycleCard(st, c, running, actions) }
    if (canCfg) key(c != null) { HardwareCard(st, c, running, actions) }

    val hist = rememberLoad(running, pollMs = 10_000, enabled = running) { g.api.feederHistory(20).objects().mapNotNull { FeedRecord.parse(it) } }
    SectionCard("Historie krmení", Icons.Default.History) {
        val h = hist.data.orEmpty()
        if (h.isEmpty()) Empty(if (running) "Zatím žádné krmení" else "Modul neběží")
        h.forEach { r ->
            ListRow(fmtWhen(r.ts), if (r.result == "vynecháno") "krmítko v tu dobu neběželo" else listOfNotNull(r.source, r.cycles?.let { plural(it, "cyklus", "cykly", "cyklů") }).joinToString(" · "), if (r.result == "ok") Icons.Default.Check else Icons.Default.Warning,
                iconTint = if (r.result == "ok") LocalSemantic.current.ok else LocalSemantic.current.err) {
                Badge(r.result, if (r.result == "ok") LocalSemantic.current.ok else LocalSemantic.current.err)
            }
        }
    }
    if (running) {
        val log = rememberLoad("log", pollMs = 3_000) { g.api.feederLog(80).objects() }
        SectionCard("Konzole", Icons.Default.Terminal) {
            val l = log.data.orEmpty()
            Mono(if (l.isEmpty()) "— prázdné —" else l.takeLast(40).joinToString("\n") { "[${it["ts"].str.orEmpty()}] ${it["msg"].str.orEmpty()}" })
        }
    }
}

/** Kdo smí měnit plán a cyklus krmení. */
private val PLAN = listOf(Perm.FEEDER, "config:fishfeeder")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleCard(st: FeederState?, cfg: kotlinx.serialization.json.JsonObject?, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    val times = remember { (st?.feedTimes ?: cfg?.get("feed_times").strings()).toMutableStateList() }
    var enabled by remember { mutableStateOf(st?.scheduleEnabled ?: (cfg?.get("schedule_enabled").bool != false)) }
    var mode by remember { mutableStateOf(st?.scheduleMode ?: cfg?.get("schedule_mode").str ?: "daily") }
    val days = remember {
        val d = st?.cycleDays ?: cfg?.get("cycle_days").arr?.map { it.strings() } ?: emptyList()
        (if (d.isEmpty()) listOf(times.toList()) else d).map { it.toMutableStateList() }.toMutableStateList()
    }
    var restart by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<((String) -> Unit)?>(null) }

    SectionCard("Plán krmení", Icons.Default.Schedule, need = PLAN) {
        ToggleRow("Automatické krmení", enabled, { enabled = it }, "Podle času RPi (NTP).")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(mode == "daily", { mode = "daily" }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Každý den stejně") }
            SegmentedButton(mode == "cycle", { mode = "cycle" }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Cyklus dnů") }
        }
        if (mode == "daily") {
            TimeChips(times)
            OutlinedButton(onClick = { picker = { t -> if (t !in times) { times.add(t); times.sort() } } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat čas") }
        } else {
            Note("Každý den cyklu má vlastní časy. Po posledním dni se začíná znovu dnem 1. Prázdný den = bez krmení.")
            days.forEachIndexed { i, d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val today = st?.cycleDay == i && !restart
                    Text("Den ${i + 1}", Modifier.width(56.dp), fontWeight = FontWeight.Bold,
                        color = if (today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Box(Modifier.weight(1f)) {
                        TimeChips(d, empty = "bez krmení") {
                            TextButton(onClick = { picker = { t -> if (t !in d) { d.add(t); d.sort() } } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Čas") }
                            if (today) Badge("dnes")
                        }
                    }
                    if (days.size > 1) SmallIconButton(Icons.Default.Delete, "Odebrat den", { days.removeAt(i) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { if (days.size >= 31) actions.toast("Maximálně 31 dní") else days.add(mutableStateListOf()) }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat den") }
                Spacer(Modifier.width(8.dp))
                Checkbox(restart, { restart = it }); Text("Dnešek jako den 1", style = MaterialTheme.typography.bodySmall)
            }
        }
        Button(enabled = !actions.isBusy("sched"), onClick = {
            val t = times.toList(); val dd = days.map { it.toList() }
            actions.run("sched", "Plán uložen") {
                if (running) g.api.setSchedule(t, enabled, mode, dd, restart).also { restart = false }
                else {
                    // Krmítko neběží: „dnešek jako den 1“ se zapíše rovnou do jeho nastavení.
                    val start = if (restart && mode == "cycle") mapOf("cycle_start" to PiTime.today().toString()) else emptyMap()
                    g.api.setConfig("fishfeeder", mapOf("feed_times" to t, "schedule_enabled" to enabled, "schedule_mode" to mode, "cycle_days" to dd) + start)
                    restart = false
                }
            }
        }) { Text("Uložit plán") }
    }
    picker?.let { cb -> TimePickDialog({ picker = null }) { cb(it); picker = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeChips(list: SnapshotStateList<String>, empty: String = "Žádné časy – krmí se jen ručně.", after: @Composable () -> Unit = {}) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (list.isEmpty()) Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        list.toList().forEach { t ->
            InputChip(selected = false, onClick = { list.remove(t) }, label = { Text(t) },
                trailingIcon = { Icon(Icons.Default.Close, "Odebrat $t", Modifier.size(16.dp)) })
        }
        after()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val state = rememberTimePickerState(8, 0, is24Hour = true)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Vyber čas") }, text = { TimePicker(state) },
        confirmButton = { TextButton(onClick = { onPick("%02d:%02d".format(state.hour, state.minute)) }) { Text("Přidat") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } })
}

@Composable
private fun CycleCard(st: FeederState?, cfg: kotlinx.serialization.json.JsonObject?, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    var cycles by remember { mutableStateOf((st?.cycles ?: cfg?.get("cycles").int ?: 2).toString()) }
    var pulse by remember { mutableStateOf((st?.pulseOnMs ?: cfg?.get("pulse_on_ms").int ?: 1000).toString()) }
    var gap by remember { mutableStateOf((st?.gapMs ?: cfg?.get("gap_ms").int ?: 15000).toString()) }
    var pause by remember { mutableStateOf((st?.pauseMs ?: cfg?.get("pause_ms").int ?: 2000).toString()) }
    SectionCard("Krmící cyklus", Icons.Default.Tune, need = PLAN) {
        Field("Počet cyklů", cycles, { cycles = it.filter(Char::isDigit) }, number = true, hint = "1–20")
        Field("Pulz relé (ms)", pulse, { pulse = it.filter(Char::isDigit) }, number = true, hint = "Jak dlouho je relé sepnuté.")
        Field("Mezera (ms)", gap, { gap = it.filter(Char::isDigit) }, number = true, hint = "Mezi 1. a 2. pulzem cyklu.")
        Field("Pauza (ms)", pause, { pause = it.filter(Char::isDigit) }, number = true, hint = "Po konci cyklu.")
        val c = cycles.toIntOrNull() ?: 1; val p = pulse.toIntOrNull() ?: 0; val gg = gap.toIntOrNull() ?: 0; val pa = pause.toIntOrNull() ?: 0
        Note("Jedno krmení potrvá cca ${fmt(c * (2.0 * p + gg + pa) / 1000, 1, " s")} ($c× [pulz $p ms → mezera $gg ms → pulz $p ms → pauza $pa ms]).")
        Button(enabled = !actions.isBusy("params"), onClick = {
            if (c !in 1..20 || p !in 50..10_000 || gg !in 0..120_000 || pa !in 0..120_000) { actions.toast("Hodnoty mimo povolený rozsah"); return@Button }
            actions.run("params", "Cyklus uložen") {
                if (running) g.api.setFeederParams(c, p, gg, pa)
                else g.api.setConfig("fishfeeder", mapOf("cycles" to c, "pulse_on_ms" to p, "gap_ms" to gg, "pause_ms" to pa))
            }
        }) { Text("Uložit cyklus") }
    }
}

@Composable
private fun HardwareCard(st: FeederState?, cfg: kotlinx.serialization.json.JsonObject?, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    var pin by remember { mutableStateOf((cfg?.get("relay_pin").int ?: st?.relayPin ?: 17).toString()) }
    var ah by remember { mutableStateOf(cfg?.get("relay_active_high").bool ?: st?.relayActiveHigh ?: true) }
    val confirm = rememberConfirm()
    SectionCard("Hardware", Icons.Default.Bolt, need = listOf(Perm.CONSOLE)) {
        Field("GPIO pin relé (BCM)", pin, { pin = it.filter(Char::isDigit) }, number = true, hint = "Výchozí 17 = fyzický pin 11.")
        ToggleRow("Aktivní HIGH", ah, { ah = it }, "Zapnuto: log. 1 (3,3 V) relé sepne.")
        Note("Ovladač GPIO: ${st?.gpioBackend ?: "—"}" + if (st?.gpioBackend == "sim") " – relé je jen simulované (chybí gpiozero/RPi.GPIO)" else "",
            if (st?.gpioBackend == "sim") NoteKind.WARN else NoteKind.INFO)
        Buttons {
            Button(onClick = {
                val p = pin.toIntOrNull()
                if (p == null || p !in 0..27) { actions.toast("Pin musí být 0–27"); return@Button }
                confirm.ask("Změnit pin/polaritu relé?", "Špatné nastavení může relé nechat sepnuté.") {
                    actions.run("hw", "Hardware uložen") { g.api.setConfig("fishfeeder", mapOf("relay_pin" to p, "relay_active_high" to ah)) }
                }
            }) { Text("Uložit") }
            if (running) Only(Perm.FEEDER) {
                OutlinedButton(enabled = !actions.isBusy("relay"), onClick = {
                    confirm.ask("Otestovat relé?", "Sepne relé na 0,5 s – krmítko může vysypat trochu krmiva.") {
                        actions.run("relay", "Relé otestováno") { g.api.testRelay(500) }
                    }
                }) { Icon(Icons.Default.Bolt, null); cz.rpicore.app.ui.components.Gap(); Text("Test relé (0,5 s)") }
            }
        }
    }
    confirm.Dialog()
}
