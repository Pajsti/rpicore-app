package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.model.ModStatus
import cz.rpicore.app.core.model.Modules
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.theme.LocalSemantic
import cz.rpicore.app.core.json.arr
import cz.rpicore.app.core.json.long
import cz.rpicore.app.core.json.double
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.FilledIconButton
import cz.rpicore.app.ui.guard.FilledTonalButton
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.IconButton
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.guard.TextButton
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OverviewScreen() {
    StatusLease(4_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val st = s ?: run { Loading(); return }
    val actions = rememberActions()
    val nav = LocalNav.current
    val sem = LocalSemantic.current
    val running = st.modules.count { (n, m) -> m.status == ModStatus.RUNNING && st.sees(n) }

    Column {
        Text(raw(st.host.hostname.ifBlank { "RPIcore" }), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(listOfNotNull(st.host.ip.takeIf { it.isNotBlank() }, st.host.uptimeS.takeIf { it > 0 }?.let { "běží " + dur(it) },
            plural(running, "aktivní modul", "aktivní moduly", "aktivních modulů")).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    st.configBroken?.let { Note("Soubor config.yaml se nepodařilo načíst. Tvoje úprava neplatí, je uložená jako ${raw(it)}", NoteKind.ERR) }

    val x = st.stats
    val tiles: List<@Composable (Modifier) -> Unit> = listOf(
        { m -> StatTile(Icons.Default.Memory, "CPU", fmt(x.cpuPercent, 0, " %"), x.cpuFreqMhz?.let { "${it.toInt()} MHz" } ?: "", x.cpuPercent, levelColor(x.cpuPercent, 70.0, 90.0), m) },
        { m -> StatTile(Icons.Default.Thermostat, "Teplota", fmt(x.cpuTemp?.takeIf { it > 0 }, 1, " °C"), x.cpuTemp.let { t -> when { t == null || t <= 0 -> ""; t >= 80 -> "Přehřívá se!"; t >= 65 -> "Teplé"; else -> "V pořádku" } }, x.cpuTemp, levelColor(x.cpuTemp, 65.0, 80.0), m) },
        { m -> StatTile(Icons.Default.Dns, "RAM", fmt(x.ramPercent, 0, " %"), "${x.ramUsedMb?.toInt() ?: 0} / ${x.ramTotalMb?.toInt() ?: 0} MB", x.ramPercent, levelColor(x.ramPercent, 75.0, 90.0), m) },
        { m -> StatTile(Icons.Default.Storage, "Disk", fmt(x.diskPercent, 0, " %"), "${fmt(x.diskFreeGb, 1, "")} GB volno", x.diskPercent, levelColor(x.diskPercent, 80.0, 92.0), m) },
    )
    TileGrid(tiles)

    if (st.advice.issues.isNotEmpty()) {
        Note("Vysoká zátěž: " + st.advice.reasons.joinToString(", ") +
            st.advice.candidates.take(3).takeIf { it.isNotEmpty() }?.let { c -> "\nZvaž zastavení: " + c.joinToString { Pages.moduleTitle(it.first) } }.orEmpty(), NoteKind.WARN)
    }

    st.climate?.let { ClimateWidget(it) }

    if ("fishfeeder" in st.available && st.sees("fishfeeder")) FeederWidget(st, actions)
    if (st.running("camera") && st.can(Perm.VIEW_STREAM)) SectionCard("Kamera", Icons.Default.Videocam, actions = { TextButton(onClick = { nav("camera") }) { Text("Otevřít") } }) {
        val box = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium)
        val problem = st.camera?.problem
        if (problem != null) CamBox(problem, box) else ServerImage("/rpicore/snapshot", box, refreshMs = 8_000, fallback = "Kamera teď neposílá obraz")
    }
    if (st.running("media") && st.sees("media")) MediaWidget(actions)

    val all = (st.available + st.modules.keys).toSet().filter { it != "tailscale" && st.sees(it) }
        .sortedWith(compareByDescending<String> { st.running(it) }.then(Modules.byTitle))
    if (all.isNotEmpty()) SectionCard("Moduly", Icons.Default.Apps, subtitle = "$running běží / ${all.size}") {
        for (n in all) {
            val m = st.module(n)
            ListRow(Pages.moduleTitle(n) + if (m.autoStart || st.autostart[n] == true) " ★" else "", m.status.label, Pages.moduleIcon(n),
                iconTint = statusColor(m.status), onClick = { nav(Pages.moduleRoute(n)) }) {
                if (n != "webui" && st.can("modules:$n")) {
                    if (m.status == ModStatus.RUNNING) SmallIconButton(Icons.Default.Stop, "Zastavit", { actions.run("mod:$n", "${Pages.moduleTitle(n)}: zastaveno") { g.api.module("stop", n) } }, enabled = !actions.isBusy("mod:$n"))
                    else SmallIconButton(Icons.Default.PlayArrow, "Spustit", { actions.run("mod:$n", "${Pages.moduleTitle(n)}: spuštěno") { g.api.module("start", n) } }, sem.ok, enabled = !actions.isBusy("mod:$n"))
                }
            }
        }
    }
}

@Composable
private fun FeederWidget(st: Status, actions: Actions) {
    val g = LocalGraph.current
    val nav = LocalNav.current
    val f = st.feeder
    SectionCard("Krmítko", cz.rpicore.app.ui.components.RpIcons.Fish, actions = { TextButton(onClick = { nav("feeder") }) { Text(if (f != null) "Nastavení" else "Otevřít") } }) {
        if (!st.running("fishfeeder") || f == null) {
            Text("Krmítko neběží", fontWeight = FontWeight.SemiBold)
            Text("Automatické krmení je vypnuté.", style = MaterialTheme.typography.bodySmall)
            if (st.can("modules:fishfeeder")) FilledTonalButton(onClick = { actions.run("mod:fishfeeder", "Krmítko spuštěno") { g.api.module("start", "fishfeeder") } }) { Text("Spustit") }
            return@SectionCard
        }
        Text(if (f.feeding) "Krmím… ${f.progress.first}/${f.progress.second}" else "Připraveno", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        KeyValue("Další", f.nextFeed?.let { fmtWhen(it) } ?: "jen ruční")
        KeyValue("Naposledy", f.lastFeed?.let { fmtWhen(it.ts) + if (it.result != "ok") " (${it.result})" else "" } ?: "—")
        FeedButton(f.feeding, actions)
    }
}

@Composable
fun FeedButton(feeding: Boolean, actions: Actions) {
    val g = LocalGraph.current
    val confirm = rememberConfirm()
    Only(Perm.FEEDER) {
    if (feeding) Button(onClick = { actions.run("feedstop", "Krmení přerušeno") { g.api.stopFeeding() } }, Modifier.fillMaxWidth().heightIn(min = 52.dp),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), enabled = !actions.isBusy("feedstop")) {
        Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp)); Text("Přerušit krmení")
    } else Button(onClick = { confirm.ask("Nakrmit teď?", "Spustí jedno krmení podle nastaveného cyklu.", danger = false) {
        actions.run("feed", "Krmení spuštěno") { g.api.feedNow() } } }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !actions.isBusy("feed")) {
        Icon(cz.rpicore.app.ui.components.RpIcons.Fish, null); Spacer(Modifier.width(6.dp)); Text("Nakrmit teď")
    }
    }
    confirm.Dialog()
}

@Composable
private fun MediaWidget(actions: Actions) {
    val g = LocalGraph.current
    val nav = LocalNav.current
    val ui by g.media.ui.collectAsStateWithLifecycle()
    val m = ui.media
    SectionCard("Média", Icons.Default.MusicNote, actions = { TextButton(onClick = { nav("media") }) { Text("Otevřít") } }) {
        NowPlaying(m, compact = true)
        if (m?.controllable == false) Text(if (m.isBluetooth) "Přehrávání ovládej v telefonu." else "Přehrávání ovládej v aplikaci Spotify.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Only("modules:media") { Transport(m?.playing == true, actions::tap, stop = m?.spotifyControl != true) }
    }
}

/** Panel klimatu: teplota, vlhkost, tlak z čidla BME280 na Pi (jako ve WebUI). */
@Composable
private fun ClimateWidget(c: cz.rpicore.app.core.model.Climate) {
    val cs = cz.rpicore.app.core.i18n.I18n.locale
    fun n(v: Double?, d: Int) = v?.let { String.format(cs, "%.${d}f", it) } ?: "—"
    val ageS = c.ts?.let { (System.currentTimeMillis() / 1000.0 - it).toLong().coerceAtLeast(0) }
    val sub = listOfNotNull(c.model, ageS?.let { if (it < 60) "před $it s" else "před ${it / 60} min" },
        if (c.stale || (c.error != null && c.hasData)) "data nejsou aktuální" else null).joinToString(" · ")
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    // Poslední hodnoty vidí každý, historii jen kdo smí na stránku Monitor.
    val history = may("read:utility")
    var wantGraphs by remember { mutableStateOf(prefs.getBoolean("clim_graphs", false)) }
    val graphs = wantGraphs && history
    var rangeH by remember { mutableIntStateOf(prefs.getInt("clim_range", 24)) }
    val g = LocalGraph.current
    val hist = rememberLoad("climhist", pollMs = 300_000, enabled = graphs && rangeH > 0 && c.hasData) {
        g.api.call("utility", "get_climate_history").arr.orEmpty().mapNotNull { climPoint(it) }
    }
    SectionCard("Klima", Icons.Default.Thermostat, subtitle = sub, actions = {
        if (c.hasData && history) SingleChoiceSegmentedButtonRow {
            listOf(false to "Hodnoty", true to "Grafy").forEachIndexed { i, (v, l) ->
                SegmentedButton(graphs == v, { wantGraphs = v; prefs.edit().putBoolean("clim_graphs", v).apply() },
                    SegmentedButtonDefaults.itemShape(i, 2), icon = {}) { Text(l, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }) {
        if (!c.hasData) {
            if (c.error != null) Note("Čidlo neodpovídá: ${c.error}", NoteKind.ERR) else Text("Čekám na první měření…", style = MaterialTheme.typography.bodySmall)
            return@SectionCard
        }
        if (graphs) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // 0 = a part of the whole stored history
                listOf(6, 24, 0).forEach { h -> FilterChip(rangeH == h, { rangeH = h; prefs.edit().putInt("clim_range", h).apply() }, label = { Text(if (h == 0) "Jiné" else "$h h") }) }
            }
            if (rangeH == 0) {
                ClimateHistory(g.api, prefs.getInt("clim_len", 72)) { prefs.edit().putInt("clim_len", it).apply() }
                return@SectionCard
            }
            val data = hist.data
            if (data == null) { if (hist.error != null) Note(hist.error!!, NoteKind.ERR) else Text("Načítám historii…", style = MaterialTheme.typography.bodySmall) }
            else ClimateCharts(data, rangeH)
            return@SectionCard
        }
        val h = c.humidity
        val hum = when { h == null -> ""; h < 30 -> "sucho"; h <= 60 -> "příjemně"; h <= 70 -> "vlhčeji"; else -> "vlhko" }
        val pTxt = c.pressureSea?.let { "u moře ${n(it, 0)} hPa" } ?: when (val t = c.trendP) { null -> ""; in Double.NEGATIVE_INFINITY..-1.5 -> "klesá – možná změna počasí"; in 1.5..Double.POSITIVE_INFINITY -> "stoupá"; else -> "stálý" }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
            ClimateItem(Icons.Default.Thermostat, "Teplota", n(c.temperature, 1), "°C", c.trendT, 0.2,
                if ((c.spanH ?: 0.0) >= 1) "${(c.spanH ?: 0.0).toInt()} h: ${n(c.tempMin, 1)}–${n(c.tempMax, 1)}" else "", Modifier.weight(1f).fillMaxHeight())
            ClimateItem(Icons.Default.WaterDrop, "Vlhkost", n(h, 0), "%", c.trendH, 1.0, hum, Modifier.weight(1f).fillMaxHeight())
            ClimateItem(Icons.Default.Speed, "Tlak", n(c.pressure, 0), "hPa", c.trendP, 0.5, pTxt, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun ClimateItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String, unit: String,
                        trend: Double?, eps: Double, sub: String, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(4.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(" $unit", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 3.dp))
            }
            if (trend != null && kotlin.math.abs(trend) >= eps) {
                val up = trend > 0
                Text((if (up) "↑ " else "↓ ") + String.format(cz.rpicore.app.core.i18n.I18n.locale, "%.1f", kotlin.math.abs(trend)) + " za h",
                    style = MaterialTheme.typography.labelSmall, color = if (up) LocalSemantic.current.warn else MaterialTheme.colorScheme.primary)
            }
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

/** Název, interpret, stav a průběh skladby (sdílí Přehled a Média). */
@Composable
fun NowPlaying(m: cz.rpicore.app.core.model.MediaState?, compact: Boolean, onSeek: ((Double) -> Unit)? = null, onArtClick: ((String) -> Unit)? = null) {
    val state = m?.state ?: "stop"
    val hasSong = state != "stop" && !m?.title.isNullOrBlank()
    val stateTxt = mapOf("play" to "Přehrává", "pause" to "Pozastaveno", "stop" to "Zastaveno", "offline" to "MPD neodpovídá")[state] ?: state
    Row(verticalAlignment = Alignment.CenterVertically) {
        val coverFile = m?.file?.takeIf { hasSong && !m.isExternal && !m.radio }
        val spCover = m?.cover?.takeIf { hasSong && m.isSpotify && it.startsWith("https://i.scdn.co/") }
        if (coverFile != null) CoverArt(coverFile, if (compact) 48.dp else 64.dp,
            Modifier.clip(MaterialTheme.shapes.medium).then(if (onArtClick != null) Modifier.clickable { onArtClick(coverFile) } else Modifier))
        else if (spCover != null) CoverArt(null, if (compact) 48.dp else 64.dp, Modifier.clip(MaterialTheme.shapes.medium), url = spCover)
        else Box(Modifier.size(if (compact) 48.dp else 64.dp).clip(MaterialTheme.shapes.medium).then(Modifier), contentAlignment = Alignment.Center) {
            Surface(color = if (m?.isSpotify == true) LocalSemantic.current.ok.copy(alpha = .2f) else MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxSize()) {}
            Icon(if (m?.isBluetooth == true) Icons.Default.Bluetooth else if (m?.radio == true) Icons.Default.Radio else Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (hasSong) raw(m!!.title) else "Nic nehraje", style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(buildString {
                val client = m?.client?.ifBlank { null }?.let { " (${raw(it)})" }.orEmpty()
                if (m?.isSpotify == true) append("Spotify Connect$client · ")
                if (m?.isBluetooth == true) append("Bluetooth$client · ")
                append(stateTxt)
                if (hasSong && m!!.artist.isNotBlank()) append(" · " + raw(m.artist))
                if (hasSong && m!!.radio) append(" · rádio")
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val d = m?.duration
    if (hasSong && d != null && d > 0) {
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(m.playing) { while (m.playing) { delay(1000); now = System.currentTimeMillis() } }
        var drag by remember { mutableStateOf<Float?>(null) }
        // Po puštění posuvníku platí nové místo, dokud ho neukáže i server (nejdéle 5 s).
        var sought by remember(m.title, m.artist) { mutableStateOf<Pair<Double, Long>?>(null) }
        fun wanted() = sought?.let { (pos, at) -> (pos + if (m.playing) maxOf(0L, now - at) / 1000.0 else 0.0).coerceAtMost(d) }
        val server = m.elapsedAt(now) ?: 0.0
        LaunchedEffect(m.receivedAtMs) { wanted()?.let { if (kotlin.math.abs(server - it) < 3) sought = null } }
        LaunchedEffect(sought) { if (sought != null) { delay(5_000); sought = null } }
        val e = wanted() ?: server
        if (onSeek != null) Slider(value = drag ?: (e / d).toFloat().coerceIn(0f, 1f), onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { now = System.currentTimeMillis(); sought = it * d to now; onSeek(it * d) }
                drag = null
            })
        else LinearProgressIndicator(progress = { (e / d).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 8.dp))
        Row { Text(mmss(drag?.let { it * d } ?: e), style = MaterialTheme.typography.labelSmall); Spacer(Modifier.weight(1f)); Text(mmss(d), style = MaterialTheme.typography.labelSmall) }
    }
}

@Composable
fun Transport(playing: Boolean, onAction: (suspend () -> Unit) -> Unit, stop: Boolean = true) {
    val g = LocalGraph.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onAction { g.media.prev() } }) { Icon(Icons.Default.SkipPrevious, "Předchozí") }
        FilledIconButton(onClick = { onAction { g.media.playPause() } }, Modifier.size(56.dp), shape = CircleShape) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pauza" else "Přehrát", Modifier.size(32.dp))
        }
        if (stop) IconButton(onClick = { onAction { g.media.stop() } }) { Icon(Icons.Default.Stop, "Stop") }
        IconButton(onClick = { onAction { g.media.next() } }) { Icon(Icons.Default.SkipNext, "Další") }
    }
}
