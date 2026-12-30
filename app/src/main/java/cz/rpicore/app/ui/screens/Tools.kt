package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.AssistChip
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.FilledTonalButton
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.IconButton
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.guard.Switch
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// ---------------------------------------------------------------- Vývoj

@Composable
fun DevScreen() = ConfigModulePage("dev") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val http = cfg["http"].obj
    val console = may(Perm.CONSOLE)
    val scripts = rememberLoad("sc", enabled = running && console) { g.api.call("dev", "list_scripts").strings() }
    val procs = rememberLoad("pr", pollMs = 10_000, enabled = running && console) { g.api.call("dev", "list_processes").objects() }
    var out by remember { mutableStateOf<Pair<String, String>?>(null) }
    val confirm = rememberConfirm()
    var en by remember { mutableStateOf(http?.get("enabled").bool == true) }
    var root by remember { mutableStateOf(http?.get("root_dir").str ?: "~/www") }
    var port by remember { mutableStateOf(http?.get("port").str ?: "8000") }
    SectionCard("HTTP souborový server", Icons.Default.Public, need = listOf(Perm.CONSOLE)) {
        ToggleRow("Zapnuto", en, { en = it }, "Port $port")
        Field("Kořenová složka", root, { root = it }); Field("Port", port, { port = it.filter(Char::isDigit) }, number = true)
        Button(onClick = { actions.run("http", "Uloženo – restartuj modul") { g.api.setConfig("dev", mapOf("http.enabled" to en, "http.root_dir" to root, "http.port" to (port.toIntOrNull() ?: 8000.also { port = "$it" }))) } }) { Text("Uložit") }
    }
    if (!console) return@ConfigModulePage
    SectionCard("Skripty (~/scripts)", Icons.Default.Code) {
        val l = scripts.data.orEmpty()
        if (l.isEmpty()) Empty(if (running) "Žádné .py skripty v ~/scripts" else "Modul neběží")
        l.forEach { s ->
            ListRow(raw(s), null, Icons.Default.Description, mono = true) {
                FilledTonalButton(enabled = !actions.isBusy("run:$s"), onClick = { confirm.ask("Spustit ${raw(s)}?", "Skript poběží na Raspberry Pi.", danger = false) {
                    actions.toast("Spouštím ${raw(s)}…")
                    actions.run("run:$s", refresh = false, onDone = { r -> val o = (r as? JsonElement).obj
                        out = raw(s) to raw(listOfNotNull(o?.get("stdout").str?.trimEnd()?.ifBlank { null },
                            o?.get("stderr").str?.trimEnd()?.ifBlank { null }?.let { "--- stderr ---\n$it" },
                            "exit ${o?.get("exit_code").str} · ${o?.get("duration_ms").str} ms").joinToString("\n\n")) }) { g.api.call("dev", "run_script", s, cls = UNSAFE_, timeoutMs = 120_000) }
                } }) { Icon(Icons.Default.PlayArrow, null); cz.rpicore.app.ui.components.Gap(); Text("Spustit") }
            }
        }
    }
    var pn by remember { mutableStateOf("") }; var pc by remember { mutableStateOf("") }
    SectionCard("Procesy", Icons.Default.Memory) {
        val l = procs.data.orEmpty()
        if (l.isEmpty()) Empty("Žádné procesy")
        l.forEach { p ->
            val n = p["name"].str.orEmpty(); val on = p["running"].bool == true
            ListRow(raw(n), raw(p["cmd"].str) + if (on) " · běží" else " · stojí", Icons.Default.Terminal, iconTint = if (on) LocalSemantic.current.ok else LocalSemantic.current.muted) {
                TextButton(onClick = { actions.run("out:$n", refresh = false, onDone = { r -> out = "Výstup: ${raw(n)}" to raw((r as? JsonElement).strings().joinToString("\n")).ifBlank { "(prázdné)" } }) {
                    g.api.call("dev", "get_process_output", n, 200) } }) { Text("Výstup") }
                if (on) TextButton(onClick = { confirm.ask("Zastavit proces ${raw(n)}?") { actions.run("stop:$n", "Zastaveno", onDone = { procs.reload() }) { g.api.call("dev", "stop_process", n, cls = IDEMP) } } }) {
                    Text("Stop", color = MaterialTheme.colorScheme.error) }
            }
        }
        Divider()
        Field("Název", pn, { pn = it }); Field("Příkaz", pc, { pc = it }, mono = true)
        Button(enabled = running, onClick = { confirm.ask("Spustit proces?", raw(pc), danger = false) {
            actions.run("start", "Proces spuštěn", onDone = { pn = ""; pc = ""; procs.reload() }) { g.api.call("dev", "start_process", pn.trim(), pc.trim(), cls = UNSAFE_) } } }) {
            Icon(Icons.Default.PlayArrow, null); cz.rpicore.app.ui.components.Gap(); Text("Spustit proces") }
    }
    confirm.Dialog()
    out?.let { (t, x) -> OutputDialog(t, x, { out = null }) }
}

// ---------------------------------------------------------------- Monitor (utility)

@OptIn(ExperimentalLayoutApi::class)
private fun gb(mb: Double?) = if ((mb ?: 0.0) >= 1024) fmt(mb!! / 1024, 1, " GB") else fmt(mb, 0, " MB")

@Composable
fun UtilityScreen() {
    StatusLease(4_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader("utility", s, actions)
    val st = s ?: return
    val x = st.stats
    TileGrid(listOf(
        { m -> StatTile(Icons.Default.Memory, "CPU", fmt(x.cpuPercent, 0, " %"), "", x.cpuPercent, levelColor(x.cpuPercent, 70.0, 90.0), m) },
        { m -> StatTile(Icons.Default.Thermostat, "Teplota", fmt(x.cpuTemp?.takeIf { it > 0 }, 1, " °C"), "", x.cpuTemp, levelColor(x.cpuTemp, 65.0, 80.0), m) },
        { m -> StatTile(Icons.Default.Dns, "RAM", fmt(x.ramPercent, 0, " %"), "", x.ramPercent, levelColor(x.ramPercent, 75.0, 90.0), m) },
        { m -> StatTile(Icons.Default.Wifi, "Síť od startu", "↓ " + gb(x.netRecvMb), "↑ " + gb(x.netSentMb), null, LocalSemantic.current.accent2, m) },
    ))
    if (!st.can("read:utility")) return
    val running = st.running("utility")
    val cfgL = rememberLoad("cfg") { g.api.config("utility").obj ?: JsonObject(emptyMap()) }
    val jobs = rememberLoad("jobs", enabled = running) { g.api.call("utility", "list_jobs").objects() }
    val confirm = rememberConfirm()
    cfgL.data?.let { cfg -> key(cfgL.version) {
        val thr = cfg["throttle"].obj
        var en by remember { mutableStateOf(thr?.get("enabled").bool == true) }
        var auto by remember { mutableStateOf(thr?.get("auto_stop").bool == true) }
        var cpu by remember { mutableStateOf(thr?.get("cpu_threshold").str ?: "90") }
        var ram by remember { mutableStateOf(thr?.get("ram_threshold").str ?: "92") }
        var temp by remember { mutableStateOf(thr?.get("temp_threshold").str ?: "80") }
        var iv by remember { mutableStateOf(cfg["monitor_interval"].str ?: "10") }
        SectionCard("Chytrý throttle", Icons.Default.Speed, need = listOf("config:utility")) {
            ToggleRow("Hlídat zátěž", en, { en = it }, "Varuje při přehřátí / vysoké zátěži.")
            ToggleRow("Automaticky zastavovat moduly", auto, { auto = it }, "Krmítko a Web UI se nikdy nezastaví.")
            Field("CPU %", cpu, { cpu = it.filter(Char::isDigit) }, number = true); Field("RAM %", ram, { ram = it.filter(Char::isDigit) }, number = true)
            Field("Teplota °C", temp, { temp = it.filter(Char::isDigit) }, number = true); Field("Interval měření (s)", iv, { iv = it.filter(Char::isDigit) }, number = true)
            Button(onClick = { actions.run("thr", "Uloženo") { g.api.setConfig("utility", mapOf("throttle.enabled" to en, "throttle.auto_stop" to auto,
                "throttle.cpu_threshold" to (cpu.toIntOrNull() ?: 90.also { cpu = "$it" }), "throttle.ram_threshold" to (ram.toIntOrNull() ?: 92.also { ram = "$it" }),
                "throttle.temp_threshold" to (temp.toIntOrNull() ?: 80.also { temp = "$it" }), "monitor_interval" to (iv.toIntOrNull() ?: 10.also { iv = "$it" }).coerceAtLeast(1))) } }) { Text("Uložit") }
        }
        ClimateSettings(cfg["climate"].obj, st.climate, running, actions)
    } }
    var n by remember { mutableStateOf("") }; var sch by remember { mutableStateOf("") }; var cmd by remember { mutableStateOf("") }
    SectionCard("Plánované úlohy", Icons.Default.Schedule, need = listOf(Perm.CONSOLE)) {
        val l = jobs.data.orEmpty()
        if (l.isEmpty()) Empty(if (running) "Žádné úlohy" else "Modul neběží")
        l.forEach { j ->
            val id = j["id"].str
            ListRow(raw("${j["name"].str} · ${j["cron"].str}"), raw(j["command"].str) + (j["run_count"].int?.takeIf { it > 0 }?.let { " · ${it}×" } ?: ""), Icons.Default.Schedule) {
                Switch(j["enabled"].bool == true, { v -> actions.run("jt:$id", refresh = false, onDone = { jobs.reload() }) { g.api.call("utility", "toggle_job", id, v, cls = IDEMP) } })
                SmallIconButton(Icons.Default.Delete, "Smazat", { confirm.ask("Smazat úlohu?", raw(j["name"].str)) { actions.run("jd", "Smazáno", onDone = { jobs.reload() }) { g.api.call("utility", "remove_job", id, cls = IDEMP) } } })
            }
        }
        Divider()
        Note("Plán: 07:30 denně · */300 každých N sekund · boot po startu")
        Field("Název", n, { n = it }); Field("Plán", sch, { sch = it }, placeholder = "07:30", mono = true); Field("Příkaz", cmd, { cmd = it }, placeholder = "bash ~/zaloha.sh", mono = true)
        Button(enabled = running, onClick = { actions.run("ja", "Úloha přidána", onDone = { jobs.reload(); n = ""; sch = ""; cmd = "" }) { g.api.call("utility", "add_job", n, sch, cmd, cls = UNSAFE_) } }) {
            Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat úlohu") }
    }
    confirm.Dialog()
}

// ---------------------------------------------------------------- Google Cast

@Composable
fun CastScreen() {
    StatusLease(5_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader("googlecast", s, actions)
    val st = s ?: return
    if (!st.sees("googlecast")) { LockedCard(Perm.CAST); return }
    val running = st.running("googlecast")
    val devs = rememberLoad("d", enabled = running) { g.api.call("googlecast", "list_devices").objects() }
    var volDev by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var mediaDev by remember { mutableStateOf<String?>(null) }
    var out by remember { mutableStateOf<String?>(null) }
    if (st.module("googlecast").status == cz.rpicore.app.core.model.ModStatus.ERROR && st.can(Perm.CONSOLE)) SectionCard {
        Note("Modul hlásí chybu – nejčastěji chybí knihovna pychromecast.", NoteKind.WARN)
        Button(enabled = !actions.isBusy("inst"), onClick = { actions.toast("Instaluji… na malém RPi to trvá i několik minut.")
            actions.run("inst", refresh = false, onDone = { r -> val o = r as? JsonObject
                out = if (o?.get("exit_code").int == 0) "Hotovo – restartuj modul Google Cast." else raw(o?.get("stdout").str ?: o?.get("stderr").str ?: o?.get("error").str) }) {
                g.api.shell("~/.rpicore-venv/bin/pip install pychromecast zeroconf 2>&1 | tail -5", 910_000) } }) { Text("Nainstalovat pychromecast") }
    }
    SectionCard("Zařízení v síti", Icons.Default.Cast, actions = { if (running) Only(Perm.CAST) { TextButton(enabled = !actions.isBusy("disc"), onClick = { actions.toast("Hledám zařízení (~10 s)…")
        actions.run("disc", refresh = false, onDone = { devs.reload() }) { g.api.call("googlecast", "discover", cls = IDEMP, timeoutMs = 30_000) } }) { Text("Hledat") } } }) {
        val l = devs.data.orEmpty()
        if (l.isEmpty()) Empty(if (running) "Nic nenalezeno – klikni Hledat" else "Modul neběží")
        l.forEach { d ->
            val n = d["name"].str.orEmpty()
            ListRow(raw(n), listOfNotNull(raw(d["model"].str ?: d["type"].str).ifEmpty { null }, d["host"].str?.let { raw(it) }, d["app"].str?.takeIf { it != "—" }?.let { raw(it) } ?: "nečinné",
                d["volume"].int?.let { "$it %" }, if (d["muted"].bool == true) "ztlumeno" else null).joinToString(" · "), Icons.Default.Cast) {
                Only(Perm.CAST) {
                    SmallIconButton(Icons.Default.VolumeUp, "Hlasitost", { volDev = n to (d["volume"].int ?: 50).toFloat() })
                    SmallIconButton(Icons.Default.PlayArrow, "Pustit", { mediaDev = n }, LocalSemantic.current.ok)
                    SmallIconButton(Icons.Default.Stop, "Zastavit", { actions.run("quit:$n", "Zastaveno", onDone = { delay(1_200); devs.reload() }) { g.api.call("googlecast", "quit_app", n, cls = IDEMP) } })
                }
            }
        }
    }
    val mode = rememberLoad("cm", st.running("camera"), enabled = st.running("camera") && st.can(Perm.VIEW_STREAM, "read:camera")) { g.api.call("camera", "get_mode").str }
    if (st.can(Perm.VIEW_STREAM, "read:camera", Perm.MOTION)) SectionCard("Kamera – Doma / Pryč", Icons.Default.Videocam, need = listOf(Perm.MOTION)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Režim: ", style = MaterialTheme.typography.bodyMedium)
            mode.data?.let { Badge(if (it == "away") "Pryč" else "Doma", if (it == "away") LocalSemantic.current.ok else LocalSemantic.current.warn) }
        }
        Buttons {
            listOf("away" to "Pryč (aktivní)", "home" to "Doma", "toggle" to "Přepnout").forEach { (m, l) ->
                OutlinedButton(onClick = { actions.run("cm", onDone = { r -> mode.reload()
                    actions.toast(if ((r as? JsonElement)?.get("mode").str == "away") "Kamera: Pryč (aktivní)" else "Kamera: Doma (neaktivní)") }) { g.api.cameraMode(m) } }) { Text(l) }
            }
        }
    }
    Note("Podporováno: Chromecast, Google TV, Android TV, Google Home / Nest. RPi a zařízení musí být ve stejné síti. Kamera (MJPEG) se na Chromecast přehrát nedá.")

    volDev?.let { (dev, v0) ->
        var v by remember(dev) { mutableFloatStateOf(v0) }
        AlertDialog(onDismissRequest = { volDev = null }, title = { Text("Hlasitost – ${raw(dev)}") }, text = {
            Column { Slider(v, { v = it }, valueRange = 0f..100f); Text("${v.toInt()} %") }
        }, confirmButton = { TextButton(onClick = { actions.run("cv", "Nastaveno", onDone = { delay(1_200); devs.reload() }) { g.api.call("googlecast", "set_volume", dev, v.toInt(), cls = IDEMP) }; volDev = null }) { Text("Nastavit") } },
            dismissButton = {
                val muted = devs.data?.firstOrNull { it["name"].str == dev }?.get("muted").bool == true
                TextButton(onClick = { actions.run("mute", if (muted) "Zvuk zapnut" else "Ztlumeno", onDone = { delay(1_200); devs.reload() }) { g.api.call("googlecast", "mute", dev, !muted, cls = IDEMP) }; volDev = null }) {
                    Text(if (muted) "Zrušit ztlumení" else "Ztlumit") }
            })
    }
    // Own stations as a shortcut.
    val radios = rememberLoad("castradio", enabled = mediaDev != null && st.running("media") && st.can("read:media")) {
        g.api.media("list_radio").objects().filter { !isDash(it["url"].str.orEmpty()) }.take(12) }
    mediaDev?.let { dev ->
        var url by remember(dev) { mutableStateOf("") }; var ct by remember(dev) { mutableStateOf("audio/mpeg") }; var title by remember(dev) { mutableStateOf("RPIcore") }
        AlertDialog(onDismissRequest = { mediaDev = null }, title = { Text("Pustit na ${raw(dev)}") }, text = {
            Column(Modifier.verticalScrollSafe(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("URL", url, { url = it }, uri = true, placeholder = "https://… (mp4, mp3, rádio)")
                Choice("Typ", listOf("video/mp4" to "Video (MP4)", "audio/mpeg" to "Audio / rádio (MP3)", "audio/aac" to "Audio (AAC)"), ct) { ct = it }
                Field("Název", title, { title = it })
                radios.data?.takeIf { it.isNotEmpty() }?.let { l -> Buttons { l.forEach { r -> val n = r["name"].str.orEmpty()
                    AssistChip({ url = r["url"].str.orEmpty(); title = n; ct = "audio/mpeg" }, { Text(raw(n)) }) } } }
            }
        }, confirmButton = { TextButton(enabled = url.isNotBlank(), onClick = {
            actions.run("cast", "Přehrává se na ${raw(dev)}", onDone = { mediaDev = null; delay(1_200); devs.reload() }) { g.api.call("googlecast", "cast_url", dev, url, ct, title, cls = UNSAFE_, timeoutMs = 30_000) } }) { Text("Pustit") } },
            dismissButton = { TextButton(onClick = { mediaDev = null }) { Text("Zrušit") } })
    }
    out?.let { OutputDialog("pychromecast", it, { out = null }) }
}

// ---------------------------------------------------------------- Logy (živě přes SSE)

private val LEVEL = Regex("""\b(ERROR|CRITICAL|WARNING|DEBUG)\b""")
private class LogLine(val text: String) { val level = LEVEL.find(text)?.value?.lowercase().orEmpty() }

/** Co z [fresh] (konec logu na serveru) za řádky [have] ještě chybí; null = nenavazuje to na sebe. */
internal fun logRest(have: List<String>, fresh: List<String>): List<String>? {
    for (i in fresh.indices.reversed()) {
        val k = minOf(i + 1, have.size, 5)      // stejných řádků může být víc, rozhodne jich několik po sobě
        if (k > 0 && fresh.subList(i + 1 - k, i + 1) == have.takeLast(k)) return fresh.drop(i + 1)
    }
    return null
}

@Composable
fun LogsScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    if (s?.can(Perm.LOGS) == false) { Column(Modifier.padding(12.dp)) { LockedCard(Perm.LOGS) }; return }
    val lines = remember { mutableStateListOf<LogLine>() }
    var filter by remember { mutableStateOf("") }
    var level by remember { mutableStateOf("") }
    var live by remember { mutableStateOf(true) }
    var liveState by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    /** Doplní konec logu ze serveru za to, co už je na obrazovce, a vrátí jeho řádky. */
    suspend fun load(): List<String> {
        val fresh = g.api.logs(400)["lines"].strings().map { it.stripAnsi().trimEnd() }
        withContext(Dispatchers.Main) {
            val rest = logRest(lines.map { it.text }, fresh)
            if (rest == null) lines.clear()
            lines.addAll((rest ?: fresh).map(::LogLine))
        }
        return fresh
    }
    LaunchedEffect(live, reload) {
        if (!live) {
            liveState = null
            if (reload > 0) runCatching { load() }.onFailure { liveState = it.message }
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                try {
                    g.client.stream("/api/logs/stream", readTimeoutMs = 0, headers = mapOf("Accept" to "text/event-stream")) { r ->
                        // Načíst až s otevřeným spojením, ať mezi tím nic nechybí. Co přišlo oběma cestami, přijde ze spojení podruhé.
                        val known = ArrayDeque(load().takeLast(100))
                        liveState = "● Živě"
                        val src = r.body.source()
                        while (true) {
                            val ln = src.readUtf8Line() ?: break
                            if (ln.startsWith("data:")) {
                                val line = runCatching { RpiJson.parseToJsonElement(ln.removePrefix("data:").trim())["line"].str }.getOrNull()?.stripAnsi()?.trimEnd() ?: continue
                                val i = known.indexOf(line)
                                if (i >= 0) { repeat(i + 1) { known.removeFirst() }; continue }
                                known.clear()
                                withContext(Dispatchers.Main) {
                                    lines.add(LogLine(line))
                                    if (lines.size > 3000) lines.removeRange(0, 1000)
                                }
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { liveState = "přerušeno, obnovuji…" }
                delay(3_000)
            }
        }
    }
    val shown = lines.filter { l ->
        val bad = l.level == "error" || l.level == "critical"
        (level != "error" || bad) && (level != "warning" || bad || l.level == "warning") && (filter.isBlank() || l.text.contains(filter, ignoreCase = true))
    }.takeLast(1500)
    val listState = rememberLazyListState()
    // Sledovat konec, dokud uživatel sám neodroluje nahoru; návrat na konec sledování obnoví.
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, fwd) -> if (scrolling) follow = !fwd }
    }
    LaunchedEffect(shown.lastOrNull(), follow) {
        if (follow && shown.isNotEmpty()) { withFrameNanos { }; listState.scrollToItem(shown.size - 1) }
    }
    val sem = LocalSemantic.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ConnectionBanner()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(filter, { filter = it }, Modifier.weight(1f), placeholder = { Text("Filtr…") }, singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                leadingIcon = { Icon(Icons.Default.Search, null) })
            FilterChip(live, { live = !live }, { Text(if (live) liveState ?: "Živě" else "Živě") })
            SmallIconButton(Icons.Default.Refresh, "Obnovit", { reload++ })
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("" to "Vše", "warning" to "Varování+", "error" to "Chyby").forEachIndexed { i, (k, l) ->
                SegmentedButton(level == k, { level = k }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(l) }
            }
        }
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(8.dp), state = listState) {
                if (shown.isEmpty() && (lines.isNotEmpty() || liveState == "● Živě")) item {
                    Text(if (lines.isEmpty()) "Log je prázdný" else "Filtru nic neodpovídá", style = MaterialTheme.typography.bodySmall, color = sem.muted) }
                items(shown) { l ->
                    val c = when (l.level) { "error", "critical" -> sem.err; "warning" -> sem.warn; "debug" -> sem.muted; else -> MaterialTheme.colorScheme.onSurface }
                    androidx.compose.material3.Text(l.text, color = c, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Terminál

private data class TermLine(val text: String, val kind: String)

@Composable
fun TerminalScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    if (s?.can(Perm.CONSOLE) == false) { Column(Modifier.padding(12.dp)) { LockedCard(Perm.CONSOLE) }; return }
    val out = rememberSaveableTerm()
    var cmd by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val hist = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val sem = LocalSemantic.current
    fun runCmd(c0: String) {
        val c = c0.trim(); if (c.isEmpty() || busy) return
        hist.remove(c); hist.add(0, c); cmd = ""; busy = true
        out.add(TermLine(raw("$ $c"), "cmd"))
        scope.launch {
            try {
                val r = g.api.shell(c)
                r["stdout"].str?.trimEnd()?.takeIf { it.isNotEmpty() }?.let { out.add(TermLine(raw(it.stripAnsi()), "")) }
                r["stderr"].str?.trimEnd()?.takeIf { it.isNotEmpty() }?.let { out.add(TermLine(raw(it.stripAnsi()), "err")) }
                r["exit_code"].int?.takeIf { it != 0 }?.let { out.add(TermLine("exit $it", "debug")) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { out.add(TermLine("Chyba: " + (if (e is cz.rpicore.app.core.net.RpiError.Timeout && e.sent) "server neodpověděl – příkaz možná proběhl" else e.message), "err"))
            } finally { busy = false; list.animateScrollToItem(maxOf(0, out.size - 1)) }
        }
    }
    val quick = listOf("df -h", "free -h", "uptime", "ip -br a", "vcgencmd measure_temp", "ps aux --sort=-%cpu | head -8", "journalctl -u rpicore -n 30 --no-pager", "systemctl --failed")
    BoxWithConstraints(Modifier.fillMaxSize()) { val tight = maxHeight < 200.dp      // na šířku s klávesnicí jen výstup a pole
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = if (tight) 4.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!tight) {
            ConnectionBanner()
            Text("Příkazy běží jako root · limit 60 s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.medium).padding(8.dp), state = list) {
                items(out) { l ->
                    Text(l.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 15.sp, color = when (l.kind) {
                        "cmd" -> MaterialTheme.colorScheme.primary; "err" -> sem.err; "debug" -> sem.muted; else -> MaterialTheme.colorScheme.onSurface })
                }
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp)) }
            }
        }
        if (!tight) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (hist.take(5) + quick.filter { it !in hist }).forEach { c -> AssistChip({ runCmd(c) }, { Text(raw(c), maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace) }, Modifier.widthIn(max = 220.dp)) }
        }
        OutlinedTextField(cmd, { cmd = it }, Modifier.fillMaxWidth(), placeholder = { Text("příkaz…") }, singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { runCmd(cmd) }),
            trailingIcon = { IconButton(onClick = { runCmd(cmd) }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.Send, "Spustit") } })
    } }
}

@Composable
private fun rememberSaveableTerm() = remember { mutableStateListOf(TermLine("rpicore terminál připraven", "cmd")) }


// ---------------------------------------------------------------- Tailscale (přes shell, jako WebUI)

@Composable
fun TailscaleScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    if (s?.can(Perm.CONSOLE) == false) { LockedCard(Perm.CONSOLE); return }
    val info = rememberLoad("ts") {
        val installed = runCatching { g.api.shell("command -v tailscale")["exit_code"].int == 0 }.getOrDefault(false)
        var ip = ""; var hn = ""; var conn = false
        if (installed) runCatching {
            val j = RpiJson.parseToJsonElement(g.api.shell("tailscale status --json 2>/dev/null")["stdout"].str.orEmpty())
            ip = j["TailscaleIPs"].strings().firstOrNull().orEmpty(); hn = j["Self"]["HostName"].str.orEmpty(); conn = j["BackendState"].str == "Running"
        }
        Triple(installed, conn, ip to hn)
    }
    var out by remember { mutableStateOf<String?>(null) }
    val confirm = rememberConfirm()
    val sem = LocalSemantic.current
    fun ts(cmd: String) = actions.run("ts", refresh = false, onDone = { r -> val o = r as? JsonObject
        out = (o?.get("stdout").str?.ifBlank { null } ?: o?.get("stderr").str?.ifBlank { null } ?: o?.get("error").str)?.let { raw(it) } ?: "hotovo"; info.reload() }) { g.api.shell(cmd, 120_000) }
    val d = info.data
    SectionCard("Tailscale", Icons.Default.VpnLock) {
        if (d == null) { Loading(); return@SectionCard }
        val (installed, conn, iphn) = d
        Badge(if (conn) "připojeno" else if (installed) "nepřipojeno" else "nenainstalováno", if (conn) sem.ok else sem.warn)
        if (conn) { KeyValue("IP", iphn.first, mono = true); KeyValue("Hostname", raw(iphn.second))
            KeyValue("Panel", "http://${raw(iphn.second)}:${g.client.activeUrl("/")?.port ?: 8888}") }
        Buttons {
            if (!installed) Button(onClick = { confirm.ask("Nainstalovat Tailscale?", "Spustí na RPi oficiální instalační skript z tailscale.com.", danger = false) { ts("curl -fsSL https://tailscale.com/install.sh | sh") } }) { Text("Nainstalovat") }
            if (installed && !conn) FilledTonalButton(onClick = { ts("tailscale up --timeout=20s 2>&1") }) { Text("Připojit") }
            if (conn) OutlinedButton(onClick = { confirm.ask("Odpojit Tailscale?", "Pokud jsi teď připojen přes Tailscale, spojení s appkou se přeruší.") { ts("tailscale down") } }) { Text("Odpojit", color = MaterialTheme.colorScheme.error) }
            if (installed) OutlinedButton(onClick = { ts("tailscale status") }) { Text("Stav") }
        }
        if (actions.isBusy("ts")) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    SectionCard("Jak na to", Icons.Default.Description) {
        Text("1. Nainstaluj Tailscale na RPi a klikni Připojit.\n2. Otevři přihlašovací odkaz z výstupu.\n3. Nainstaluj Tailscale do telefonu (stejný účet).\n4. V Nastavení → Servery vyplň Tailscale adresu – appka mezi domácí sítí a Tailscale přepíná sama.",
            style = MaterialTheme.typography.bodyMedium)
        Note("Soukromé – přístup mají jen tvoje zařízení.")
    }
    confirm.Dialog()
    out?.let { OutputDialog("Tailscale", it, { out = null }) }
}

/** Nastavení čidla klimatu (BME280) – utility.climate; uložené hodnoty platí do pár sekund bez restartu. */
@Composable
private fun ClimateSettings(cl: JsonObject?, now: cz.rpicore.app.core.model.Climate?, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    var en by remember { mutableStateOf(cl?.get("enabled").bool != false) }
    var alt by remember { mutableStateOf(cl?.get("altitude_m").double?.toInt()?.toString() ?: "0") }
    var iv by remember { mutableStateOf(cl?.get("interval").double?.toInt()?.toString() ?: "30") }
    var bus by remember { mutableStateOf(cl?.get("bus").double?.toInt()?.toString() ?: "3") }
    var addr by remember { mutableStateOf(cl?.get("address").str ?: "0x76") }
    SectionCard("Čidlo klimatu", Icons.Default.Thermostat, need = listOf("config:utility")) {
        Text(when {
            now == null -> "Čidlo vypnuté nebo modul Monitor neběží."
            now.error != null && !now.hasData -> "Čidlo neodpovídá: ${now.error}"
            !now.hasData -> "Čekám na první měření…"
            else -> "Teď: ${fmt(now.temperature, 1, " °C")} · ${fmt(now.humidity, 0, " %")} · ${fmt(now.pressure, 0, " hPa")}" +
                (now.pressureSea?.let { " (u moře ${fmt(it, 0, " hPa")})" } ?: "") + (now.model?.let { " · $it" } ?: "")
        }, style = MaterialTheme.typography.bodySmall,
            color = if (now?.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        ToggleRow("Měřit teplotu, vlhkost a tlak", en, { en = it }, "Čidlo BME280 / BMP280 na I2C – panel Klima na přehledu.")
        Field("Nadmořská výška (m)", alt, { alt = it.filter(Char::isDigit).take(4) }, number = true)
        Text("Pro přepočet tlaku na hladinu moře (jako v předpovědi počasí). 0 = nepřepočítávat.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field("Interval měření (s)", iv, { iv = it.filter(Char::isDigit).take(4) }, number = true)
        Field("I2C sběrnice (/dev/i2c-N)", bus, { bus = it.filter(Char::isDigit).take(2) }, number = true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Adresa", style = MaterialTheme.typography.bodyMedium)
            listOf("0x76", "0x77").forEach { a -> FilterChip(addr == a, { addr = a }, { Text(a) }) }
        }
        Button(onClick = {
            val i = iv.toIntOrNull() ?: 30
            if (i < 5) { actions.toast("Interval aspoň 5 s"); return@Button }
            actions.run("climate", "Uloženo") {
                g.api.setConfig("utility", mapOf("climate.enabled" to en, "climate.altitude_m" to (alt.toIntOrNull() ?: 0.also { alt = "$it" }),
                    "climate.interval" to i, "climate.bus" to (bus.toIntOrNull() ?: 3.also { bus = "$it" }), "climate.address" to addr))
                if (running) g.api.call("utility", "climate_apply", cls = IDEMP)
                delay(1500)
            }
        }) { Text("Uložit") }
    }
}
