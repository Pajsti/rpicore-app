package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.RequestClass
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.danger
import cz.rpicore.app.ui.guard.FilledTonalButton
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.Free
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

private val IDEM = RequestClass.IDEMPOTENT_WRITE
private val UNSAFE = RequestClass.UNSAFE

/** Pouštět hudbu a měnit hlasitost; měnit nastavení modulu. Něco smí každý, kdo má jedno z toho. */
private const val PLAY = "modules:media"
private const val SETUP = "config:media"

internal fun isDash(u: String) = Regex("""\.mpd(\?|$)|/dash/""", RegexOption.IGNORE_CASE).containsMatchIn(u)

@Composable
fun MediaScreen() {
    StatusLease(3_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    if (s?.sees("media") == false) { LockedCard(Perm.READ); return }
    ModuleHeader("media", s, actions)
    NeedRunning("media", s, actions, "Přehrávání")
    val running = s?.running("media") == true
    val cfgL = rememberLoad("cfg", enabled = s != null) { g.api.config("media").obj ?: JsonObject(emptyMap()) }
    val cfg = cfgL.data

    PlayerCard(running, cfg, actions)
    if (running) {
        // Kam zvuk opravdu jde: s PipeWire BT reproduktor, když je připojený, jinak USB DAC.
        val sink = rememberLoad("sink", pollMs = 30_000) { g.api.media("current_sink").obj }
        sink.data?.let { k ->
            val name = k["name"].str
            when {
                k["kind"].str == "unknown" -> {}
                name == null -> Note("Žádný zvukový výstup – je připojený reproduktor nebo USB DAC?", NoteKind.WARN)
                else -> Note("Hraje do: ${raw(name)}" + if (cfg?.get("bluetooth")?.get("enabled").bool == true && k["kind"].str != "bluetooth") " (reproduktor Bluetooth není připojený)" else "")
            }
        }
    }
    val spc = s?.media?.spotifyControl == true
    if (running) { if (spc) SpotifyQueueCard() else QueueCard(actions) }
    if (running) LibraryCard(actions)
    RadioCard(cfg, cfgL.error, running, actions) { cfgL.refresh() }

    var more by rememberSaveable { mutableStateOf(false) }
    if (cfg != null) {
        ListRow("Nastavení přehrávání", "výstup zvuku · Spotify · MPD · Cast", Icons.Default.Tune, onClick = { more = !more }) {
            Icon(if (more) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        }
        Reveal(more) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                key(cfgL.version) {
                    AudioOutCard(cfg, running, actions)
                    if (running) BtReceiverCard(actions)
                    SpotifyCard(cfg, actions)
                    if (running) SpotifyEngineCard(actions)
                    MpdCard(cfg, running, actions)
                    if (running) CastReceiverCard(cfg, actions)
                }
            }
        }
    }
}

/** Výběr obrázku z galerie → čtverec 512 px JPEG → `media.set_cover` pro danou písničku. */
@Composable
private fun rememberCoverPicker(actions: Actions): (String) -> Unit {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val f = target ?: return@rememberLauncherForActivityResult
        target = null
        if (uri == null) return@rememberLauncherForActivityResult
        actions.run("cover", "Obal uložen", refresh = false, onDone = { Covers.invalidate(f) }) {
            val b64 = withContext(Dispatchers.IO) { Covers.encodeForUpload(ctx, uri) }
            g.api.media("set_cover", f, b64, cls = IDEM, timeoutMs = 30_000)
        }
    }
    return { file -> target = file; launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

@Composable
private fun PlayerCard(running: Boolean, cfg: JsonObject?, actions: Actions) {
    val g = LocalGraph.current
    val ui by g.media.ui.collectAsStateWithLifecycle()
    val m = ui.media
    val run: (suspend () -> Unit) -> Unit = actions::tap
    SectionCard(need = listOf(PLAY)) {
        val pickCover = rememberCoverPicker(actions)
        val confirm = rememberConfirm()
        val sp = m?.spotifyControl == true
        NowPlaying(m, compact = false, onSeek = if (m != null && m.seekable && may(PLAY)) ({ v -> run { g.media.seek(v) } }) else null,
            onArtClick = if (running && may(PLAY, SETUP)) pickCover else null)
        val coverFile = m?.file?.takeIf { running && m.active && !m.isExternal && !m.radio }
        if (coverFile != null && may(PLAY, SETUP)) Free { Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Obal:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ pickCover(coverFile) }) { Text("Nahrát vlastní") }
            TextButton({ confirm.ask("Odebrat nahraný obal? Zůstane obal vložený v souboru (pokud ho má).") {
                actions.run("coverrm", refresh = false, onDone = { Covers.invalidate(coverFile) }) { g.api.media("remove_cover", coverFile, cls = IDEM) } } }) { Text("Odebrat") }
        } }
        confirm.Dialog()
        if (m?.controllable == false) Text(if (m.isBluetooth) "Přehrávání ovládej v telefonu." else "Přehrávání ovládej v aplikaci Spotify.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (running) Transport(m?.playing == true, run, stop = !sp)
        if (running && sp) {
            // Spotify Soloist: náhodně a opakování (vypnuto → playlist → skladba) jako v aplikaci Spotify
            val rep = m?.repeatMode ?: "off"
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(m?.shuffle == true, { run { g.media.setRandom(m?.shuffle != true) } }, { Text("Náhodně") }, leadingIcon = { Icon(Icons.Default.Shuffle, null) })
                Spacer(Modifier.width(8.dp))
                FilterChip(rep != "off", { run { g.media.setSpotifyRepeat(when (rep) { "off" -> "context"; "context" -> "track"; else -> "off" }) } },
                    { Text(when (rep) { "context" -> "Opakovat playlist"; "track" -> "Opakovat skladbu"; else -> "Opakovat" }) },
                    leadingIcon = { Icon(if (rep == "track") Icons.Default.RepeatOne else Icons.Default.Repeat, null) })
            }
            m?.context?.let { c ->
                val t = mapOf("playlist" to "Playlist", "album" to "Album", "artist" to "Interpret", "show" to "Podcast")[m.contextType]
                Text(if (t != null) "$t: ${raw(c)}" else raw(c), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(ui.random == true, { run { g.media.setRandom(ui.random != true) } }, { Text("Náhodně") }, leadingIcon = { Icon(Icons.Default.Shuffle, null) })
                Spacer(Modifier.width(8.dp))
                FilterChip(ui.repeat == true, { run { g.media.setRepeat(ui.repeat != true) } }, { Text("Opakovat") }, leadingIcon = { Icon(Icons.Default.Repeat, null) })
            }
            // Po dohrání fronty pokračovat další písničkou z knihovny (server: autoplay_library).
            val auto = m?.autoplay != false
            Only(PLAY, SETUP) { FilterChip(auto, { actions.run("autoplay", if (auto) "Po frontě přehrávání skončí" else "Po frontě pokračuje knihovna") { g.api.media("set_autoplay", !auto, cls = IDEM) } },
                { Text("Pokračovat knihovnou") }, leadingIcon = { Icon(Icons.Default.AllInclusive, null) }) }
        }
        if (running) {
            // Hlasitost přehrávače (MPD mixer) – posílá se až po puštění posuvníku, jako `onchange` ve WebUI.
            val serverVol = s_volume(m?.volume)
            var vol by remember { mutableStateOf<Float?>(null) }
            if ((m?.volume ?: 0) < 0) Note("Přehrávač nemá softwarový mixer – hlasitost řídí výstupní zařízení.", NoteKind.WARN)
            else VolumeRow(Icons.AutoMirrored.Filled.VolumeUp, if (sp) "DAC" else "Hlasitost", vol ?: serverVol, { vol = it }) {
                val v = vol?.toInt() ?: return@VolumeRow
                actions.latest("vol", v, onDone = { sent -> withTimeoutOrNull(3_000) { g.server.refresh() }; if (vol?.toInt() == sent) vol = null },
                    onFail = { vol = null }) { g.api.setVolume(it) }
            }
            // Spotify Soloist má vlastní hlasitost (jako posuvník v aplikaci Spotify) – druhý posuvník
            if (sp) {
                var spVol by remember { mutableStateOf<Float?>(null) }
                VolumeRow(Icons.Default.MusicNote, "Spotify", spVol ?: s_volume(m?.spotifyVolume), { spVol = it }, enabled = m?.spotifyVolume != null) {
                    val v = spVol?.toInt() ?: return@VolumeRow
                    actions.latest("spvol", v, onDone = { sent -> delay(600); withTimeoutOrNull(3_000) { g.server.refresh() }; if (spVol?.toInt() == sent) spVol = null },
                        onFail = { spVol = null }) { g.media.setSpotifyVolume(it) }
                }
            }
            if (cfg?.get("bluetooth")?.get("enabled").bool == true) BtVolumeRow(actions)
        }
    }
}

private fun s_volume(v: Int?) = (v ?: 0).coerceIn(0, 100).toFloat()

@Composable
private fun VolumeRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: Float, onChange: (Float) -> Unit, enabled: Boolean = true, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(label, Modifier.padding(horizontal = 8.dp).width(92.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(value, onChange, Modifier.weight(1f), enabled = enabled, valueRange = 0f..100f, onValueChangeFinished = onDone)
        Text(if (enabled) "${value.toInt()} %" else "—", Modifier.padding(start = 8.dp).width(48.dp), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun BtVolumeRow(actions: Actions) {
    val g = LocalGraph.current
    val bt = rememberLoad("bt", pollMs = 15_000) { g.api.btGetVolume().obj }
    var v by remember { mutableStateOf<Float?>(null) }
    val d = bt.data
    val available = d?.get("available").bool == true && d["volume"].int != null
    VolumeRow(Icons.Default.Bluetooth, "Reproduktor", v ?: (d?.get("volume").int ?: 0).toFloat(), { v = it }, enabled = available) {
        val x = v?.toInt() ?: return@VolumeRow
        actions.latest("btvol", x, onDone = { sent -> runCatching { bt.data = g.api.btGetVolume().obj }; if (v?.toInt() == sent) v = null },
            onFail = { v = null }) { g.api.btSetVolume(it) }
    }
    if (!available && !bt.loading) Text("Bluetooth reproduktor není připojen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun qName(i: JsonObject): String {
    val t = i["title"].str; val a = i["artist"].str
    if (!t.isNullOrBlank()) return if (!a.isNullOrBlank()) "$a – $t" else t
    i["name"].str?.takeIf { it.isNotBlank() }?.let { return it }
    val f = i["file"].str.orEmpty()
    return if ("://" in f) f else f.substringAfterLast('/').substringBeforeLast('.')
}

@Composable
private fun QueueCard(actions: Actions) {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val m = s?.media
    val q = rememberLoad("q", "${m?.qlen}:${m?.pos}:${m?.state}") { g.api.media("queue_list").obj ?: JsonObject(emptyMap()) }
    val confirm = rememberConfirm()
    val items = q.data?.get("items").objects()
    val cur = q.data?.get("current").int
    SectionCard("Fronta", Icons.AutoMirrored.Filled.QueueMusic, subtitle = if (items.isNotEmpty()) plural(items.size, "skladba", "skladby", "skladeb") else null, need = listOf(PLAY), actions = {
        if (items.isNotEmpty()) SmallIconButton(Icons.Default.DeleteSweep, "Vymazat frontu", { confirm.ask("Vymazat celou frontu?") {
            actions.run("qclear", "Fronta vymazána", onDone = { q.reload() }) { g.api.media("queue_clear", cls = IDEM) } } })
    }) {
        if (q.data == null && q.error != null) ErrorCard(q.error!!) { q.reload() }
        if (items.isEmpty() && q.data != null) Empty("Fronta je prázdná" + (if (m?.autoplay != false) " – po dohrání pokračuje knihovna" else "") + ". Písničky přidáš tlačítkem +.")
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(items.filter { it["pos"].int != null }) { i ->
                val pos = i["pos"].int ?: 0
                val isCur = pos == cur
                val state = q.data?.get("state").str
                ListRow(raw(qName(i)), listOfNotNull(if (isCur) mapOf("play" to "hraje", "pause" to "pozastaveno", "stop" to "další na řadě")[state] else null,
                    i["duration"].double?.takeIf { it > 0 }?.let { mmss(it) }).joinToString(" · "),
                    onClick = { actions.run("qplay", onDone = { delay(400); q.reload() }) { g.api.media("queue_play", pos, cls = IDEM) } },
                    leading = {
                        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                            if (isCur && state == "play") Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = MaterialTheme.colorScheme.primary)
                            else Text("${pos + 1}", style = MaterialTheme.typography.labelSmall, color = if (isCur) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }) {
                    SmallIconButton(Icons.Default.Close, "Odebrat z fronty", { actions.run("qrm", onDone = { q.reload() }) { g.api.media("queue_remove", pos, cls = UNSAFE) } })
                }
            }
        }
    }
    confirm.Dialog()
}

/** Fronta Spotify (Soloist `get_queue`): jen ke čtení, pořadí se mění v aplikaci Spotify. */
@Composable
private fun SpotifyQueueCard() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val m = s?.media
    val q = rememberLoad("spq", "${m?.title}|${m?.artist}|${m?.shuffle}") { g.api.spotifyQueue(20).obj ?: JsonObject(emptyMap()) }
    val up = q.data?.get("upcoming").objects()
    SectionCard("Fronta", Icons.AutoMirrored.Filled.QueueMusic, subtitle = if (up.isNotEmpty()) plural(up.size, "skladba", "skladby", "skladeb") else null) {
        Text("Fronta Spotify – pořadí měníš v aplikaci Spotify.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (q.data == null && q.error != null) ErrorCard(q.error!!) { q.reload() }
        Column(Modifier.heightIn(max = 360.dp).verticalScrollSafe()) {
            if (m != null && m.active) ListRow(raw(listOf(m.artist, m.title).filter { it.isNotBlank() }.joinToString(" – ")), if (m.playing) "hraje" else "pozastaveno",
                leading = { Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Filled.VolumeUp, null, tint = MaterialTheme.colorScheme.primary) } })
            up.forEachIndexed { n, i ->
                ListRow(raw(listOf(i["artist"].str.orEmpty(), i["title"].str.orEmpty()).filter { it.isNotBlank() }.joinToString(" – ")),
                    i["duration"].double?.takeIf { it > 0 }?.let { mmss(it) },
                    leading = { Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) {
                        Text("${n + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } })
            }
        }
    }
}

@Composable
fun Modifier.verticalScrollSafe(): Modifier = this.then(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()))

@Composable
private fun LibraryCard(actions: Actions) {
    val g = LocalGraph.current
    var path by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val pickCover = rememberCoverPicker(actions)
    val lib = rememberLoad(path) { g.api.media("browse", path, timeoutMs = 20_000).objects().filter { it["directory"] != null || it["file"] != null } }
    val play = may(PLAY)
    val covers = may(PLAY, SETUP)
    SectionCard("Knihovna", Icons.Default.LibraryMusic, actions = { Only(PLAY) {
        SmallIconButton(Icons.Default.PlayArrow, "Přehrát vše", { actions.run("lib", "Přehrávám") { g.api.media("play_file", path, cls = UNSAFE) } }, LocalSemantic.current.ok)
        SmallIconButton(Icons.Default.Refresh, "Aktualizovat knihovnu", { actions.run("libupd", "Knihovna se aktualizuje…", onDone = { delay(2500); lib.reload() }) { g.api.media("update_library", cls = IDEM) } })
    } }) {
        // drobečková navigace
        val parts = if (path.isEmpty()) emptyList() else path.split('/')
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            (listOf("Hudba" to "") + parts.mapIndexed { i, p -> p to parts.take(i + 1).joinToString("/") }).forEachIndexed { i, (n, p) ->
                if (i > 0) Text(" / ", style = MaterialTheme.typography.bodySmall)
                Text(if (i == 0) n else raw(n), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (i == parts.size) FontWeight.Bold else null,
                    color = if (i == parts.size) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    modifier = if (i == parts.size) Modifier else Modifier.clickable { path = p; query = "" })
            }
        }
        val all = lib.data.orEmpty()
        Field("Hledat (${all.size})…", query, { query = it }, placeholder = null)
        fun name(i: JsonObject): String = i["directory"].str?.substringAfterLast('/') ?: qName(i)
        val q = query.trim().lowercase()
        val items = if (q.isEmpty()) all else all.filter { (name(it) + " " + it["album"].str.orEmpty() + " " + (it["file"].str ?: it["directory"].str.orEmpty())).lowercase().contains(q) }
        when {
            lib.data == null && lib.error != null -> ErrorCard(lib.error!!) { lib.reload() }
            lib.loading && lib.data == null -> Loading()
            items.isEmpty() -> Empty(if (q.isNotEmpty()) "Nic nenalezeno" else "Prázdné – nahraj hudbu do ~/Music a klikni na Aktualizovat knihovnu.")
        }
        LazyColumn(Modifier.heightIn(max = 480.dp), state = remember(path, q) { LazyListState() }) {
            items(items) { i ->
                val dir = i["directory"].str
                if (dir != null) ListRow(raw(name(i)), "složka", Icons.Default.Folder, onClick = { path = dir; query = "" }) { Only(PLAY) {
                    SmallIconButton(Icons.Default.PlayArrow, "Přehrát složku", { actions.run("lib", "Přehrávám") { g.api.media("play_file", dir, cls = UNSAFE) } }, LocalSemantic.current.ok)
                    SmallIconButton(Icons.AutoMirrored.Filled.PlaylistAdd, "Přidat do fronty", { actions.run("libq", "Přidáno do fronty") { g.api.media("queue_add", dir, cls = UNSAFE) } })
                } } else {
                    val f = i["file"].str.orEmpty()
                    // klik pustí jen tuhle písničku; fronta zůstane prázdná a po konci pokračuje knihovna
                    ListRow(raw(name(i)), listOfNotNull(i["album"].str?.takeIf { it.isNotBlank() }?.let { raw(it) }, (i["duration"].double ?: i["time"].double)?.takeIf { it > 0 }?.let { mmss(it) }).joinToString(" · "),
                        onClick = if (play) ({ actions.run("lib", "Přehrávám") { g.api.media("play_track", f, cls = UNSAFE) } }) else null,
                        leading = { CoverArt(f, 40.dp, Modifier.clip(MaterialTheme.shapes.small).then(if (covers) Modifier.clickable { pickCover(f) } else Modifier)) }) {
                        Only(PLAY) { SmallIconButton(Icons.AutoMirrored.Filled.PlaylistAdd, "Přidat do fronty", { actions.run("libq", "Přidáno do fronty") { g.api.media("queue_add", f, cls = UNSAFE) } }) }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioCard(cfg: JsonObject?, error: String?, running: Boolean, actions: Actions, reload: () -> Unit) {
    val g = LocalGraph.current
    val confirm = rememberConfirm()
    var n by remember { mutableStateOf("") }
    var u by remember { mutableStateOf("") }
    val stations = cfg?.get("radio_stations").objects()
    if (cfg == null && !running) return
    SectionCard("Internetová rádia", Icons.Default.Radio) {
        if (cfg == null) { if (error != null) Note(error, NoteKind.ERR) else Loading() }
        if (cfg != null && stations.isEmpty()) Empty("Žádné stanice")
        stations.forEach { r ->
            val name = r["name"].str.orEmpty(); val url = r["url"].str.orEmpty()
            ListRow(raw(name), raw(url), Icons.Default.Radio, trailing = {
                if (isDash(url)) Badge("nespolehlivé", LocalSemantic.current.warn)
                if (running) Only(PLAY) { SmallIconButton(Icons.Default.PlayArrow, "Přehrát", { actions.run("radio", "Hraje: ${raw(name)}") { g.api.media("play_radio", name, cls = UNSAFE) } }, LocalSemantic.current.ok) }
                Only(PLAY, SETUP) { SmallIconButton(Icons.Default.Delete, "Odebrat", { confirm.ask("Odebrat stanici ${raw(name)}?") { actions.run("rrm", "Odebráno", onDone = { reload() }) { g.api.media("remove_radio", name, cls = IDEM) } } }) }
            })
        }
        if (running && may(PLAY, SETUP)) {
            Divider()
            Field("Název", n, { n = it }, placeholder = "Radiožurnál")
            Field("URL streamu", u, { u = it }, uri = true, placeholder = "https://…", hint = "Přímý MP3/AAC stream. Adresy najdeš na radio-browser.info.")
            Button(onClick = {
                val nn = n.trim(); val uu = u.trim()
                if (nn.isEmpty() || uu.isEmpty()) { actions.toast("Vyplň název i URL"); return@Button }
                val add = { actions.run("radd", "Stanice přidána", onDone = { n = ""; u = ""; reload() }) { g.api.media("add_radio", nn, uu, cls = IDEM) } }
                if (isDash(uu)) confirm.ask("Přidat DASH stream?", "Tohle je DASH stream (.mpd). Na Raspberry Pi Zero se nestíhá dekódovat a po chvíli přestane hrát. Použij radši přímý MP3/AAC stream.", danger = false) { add() }
                else add()
            }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat stanici") }
        }
    }
    confirm.Dialog()
}

@Composable
private fun AudioOutCard(cfg: JsonObject, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    val bt = cfg["bluetooth"].obj; val dac = cfg["usb_dac"].obj
    var mode by remember { mutableStateOf(if (bt?.get("enabled").bool == true) "bt" else if (dac?.get("enabled").bool == true) "dac" else "default") }
    var card by remember { mutableStateOf(dac?.get("card").str.orEmpty()) }
    var mac by remember { mutableStateOf(bt?.get("mac").str.orEmpty()) }
    var output by remember { mutableStateOf<String?>(null) }
    var scan by remember { mutableStateOf<List<JsonObject>?>(null) }
    var cards by remember { mutableStateOf<List<JsonObject>?>(null) }
    SectionCard("Zvukový výstup", Icons.AutoMirrored.Filled.VolumeUp, need = listOf(SETUP)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("default" to "Výchozí", "dac" to "USB DAC", "bt" to "Bluetooth").forEachIndexed { i, (k, l) ->
                SegmentedButton(mode == k, { mode = k }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(l) }
            }
        }
        if (mode == "dac") {
            Field("Název karty DACu", card, { card = it }, placeholder = "prázdné = první USB karta")
            if (running) OutlinedButton(onClick = { actions.run("cards", refresh = false, onDone = { cards = (it as? kotlinx.serialization.json.JsonElement).objects() }) { g.api.media("list_audio_cards") } }) { Text("Zvukové karty") }
            cards?.let { l -> if (l.isEmpty()) Empty("Žádné karty") else l.forEach { c ->
                ListRow(raw("${c["index"].str}: ${c["name"].str}"), raw(c["short"].str), Icons.Default.Memory, onClick = { card = c["name"].str.orEmpty() }) { if (c["usb"].bool == true) Badge("USB", LocalSemantic.current.ok) } } }
        }
        if (mode == "bt") {
            Field("MAC adresa reproduktoru", mac, { mac = it.uppercase() }, placeholder = "AA:BB:CC:DD:EE:FF", mono = true)
            if (running) Buttons { Only(PLAY) {
                FilledTonalButton(enabled = !actions.isBusy("scan"), onClick = {
                    scan = null; actions.toast("Hledám ~12 s… dej reproduktor do párovacího režimu.")
                    actions.run("scan", refresh = false, onDone = { scan = (it as? kotlinx.serialization.json.JsonElement).objects() }) { g.api.media("bt_scan", 12, timeoutMs = 40_000) }
                }) { Text(if (actions.isBusy("scan")) "Hledám…" else "Hledat zařízení") }
                OutlinedButton(onClick = { if (mac.isBlank()) actions.toast("Zadej MAC") else actions.run("btc", "Připojeno") { g.api.media("bt_connect", mac.trim(), cls = IDEM, timeoutMs = 40_000) } }) { Text("Připojit") }
                TextButton(onClick = { actions.run("btd", "Odpojeno") { g.api.media("bt_disconnect", cls = IDEM, timeoutMs = 20_000) } }) { Text("Odpojit", color = danger()) }
            } }
            scan?.let { l ->
                val named = l.filter { !it["name"].str.isNullOrBlank() }
                if (named.isEmpty()) Empty(if (l.isNotEmpty()) "Žádné pojmenované zařízení – je reprák v párovacím režimu?" else "Nic nenalezeno")
                named.forEach { d ->
                    val m = d["mac"].str.orEmpty()
                    ListRow(raw(d["name"].str), raw(m), Icons.Default.Bluetooth) {
                        Only(PLAY) { TextButton(onClick = {
                            actions.toast("Páruji ${raw(m)} (~20 s)…")
                            actions.run("pair", refresh = false, onDone = { r ->
                                val o = (r as? kotlinx.serialization.json.JsonElement).obj
                                output = (if (o?.get("ok").bool == true) "Spárováno – ulož výstup „Bluetooth“ a restartuj modul Média.\n\n" else "Párování selhalo\n\n") +
                                    o?.get("steps").objects().joinToString("\n") { (if (it["ok"].bool == true) "✓ " else "✗ ") + it["step"].str + (it["output"].str?.let { o2 -> "\n   ${raw(o2)}" } ?: "") }
                                if (o?.get("ok").bool == true) mac = m
                            }) { g.api.media("bt_pair", m, cls = UNSAFE, timeoutMs = 60_000) }
                        }) { Text("Spárovat") } }
                        TextButton(onClick = { mac = m }) { Text("Použít") }
                    }
                }
            }
        }
        Button(onClick = {
            actions.run("ao", "Výstup uložen – restartuj modul Média") {
                g.api.setConfig("media", mapOf("usb_dac.enabled" to (mode == "dac"), "usb_dac.card" to card, "bluetooth.enabled" to (mode == "bt"), "bluetooth.mac" to mac.trim().uppercase()))
            }
        }) { Text("Uložit výstup") }
    }
    output?.let { OutputDialog("Párování", it, { output = null }) }
}

/** Telefon hraje do RPIcore jako do Bluetooth reproduktoru (server: media.bt_receiver_*). */
@Composable
private fun BtReceiverCard(actions: Actions) {
    val g = LocalGraph.current
    var pairing by remember { mutableStateOf(false) }
    val st = rememberLoad("btrx", pollMs = if (pairing) 3_000 else 15_000) { g.api.media("bt_receiver_status", true).obj }
    val sem = LocalSemantic.current
    val confirm = rememberConfirm()
    SectionCard("Bluetooth přijímač", Icons.Default.Bluetooth, need = listOf(PLAY, SETUP)) {
        val d = st.data
        if (d == null) { Text(st.error ?: "Načítám…", style = MaterialTheme.typography.bodySmall); return@SectionCard }
        val enabled = d["enabled"].bool == true
        val speaker = d["speaker_connected"].bool == true
        val isPairing = d["pairing"].bool == true
        LaunchedEffect(isPairing) { pairing = isPairing }     // poll faster while the Pi is visible
        var name by remember(d["name"].str) { mutableStateOf(d["name"].str ?: "RPIcore") }
        val reload: suspend (Any?) -> Unit = { st.reload() }
        ToggleRow("Telefon → RPIcore přes Bluetooth", enabled, { on ->
            actions.run("btrx-en", if (on) "Zapnuto" else "Vypnuto", onDone = reload) { g.api.media("bt_receiver_set", on, name, cls = IDEM) }
        }, "Telefon se k RPIcore připojí jako k reproduktoru „${raw(name)}“. Hraje do USB DACu.")
        Badge(when {
            speaker -> "vypnuto – je připojený reproduktor"
            !enabled -> "vypnuto"
            isPairing -> "viditelný ještě ${d["pairing_left"].int ?: 0} s"
            else -> "zapnuto"
        }, if (enabled && !speaker) sem.ok else sem.muted)
        d["streaming"].obj?.let { s ->
            Note("Hraje z telefonu ${raw(s["name"].str)}" + (s["title"].str?.takeIf { it.isNotBlank() }?.let { ": ${raw(it)}" } ?: ""))
        }
        Note("Když se RPIcore připojí ke svému Bluetooth reproduktoru, přijímač se vypne a telefony odpojí. Pi Zero má jedno rádio pro Wi-Fi i Bluetooth, obojí najednou by sekalo.")
        Field("Název pro telefony", name, { name = it })
        Buttons {
            OutlinedButton(onClick = { actions.run("btrx-name", "Uloženo", onDone = reload) { g.api.media("bt_receiver_set", enabled, name.trim(), cls = IDEM) } }) { Text("Uložit") }
            if (enabled && !speaker) Only(PLAY) {
                if (isPairing) OutlinedButton(onClick = { actions.run("btrx-pair", onDone = reload) { g.api.media("bt_receiver_stop_pairing", cls = IDEM) } }) { Text("Skrýt") }
                else Button(onClick = { actions.run("btrx-pair", "Teď v Bluetooth nastavení telefonu vyber „${raw(name)}“ a potvrď párování", onDone = reload) {
                    g.api.media("bt_receiver_pair", cls = IDEM) } }) { Text("Spárovat nový telefon") }
            }
        }
        d["phones"].arr?.mapNotNull { it.obj }?.forEach { p ->
            val mac = p["mac"].str ?: return@forEach
            val pn = p["name"].str ?: mac
            ListRow(raw(pn), raw(mac) + when {
                p["streaming"].bool == true -> " · hraje"
                p["connected"].bool == true -> " · připojený"
                p["blocked"].bool == true -> " · čeká na odpojení repráku"
                else -> ""
            }, Icons.Default.Bluetooth) { Only(PLAY) {
                if (p["connected"].bool == true) TextButton({ actions.run("btrx-dc", "Odpojeno", onDone = reload) { g.api.media("bt_receiver_disconnect", mac, cls = IDEM) } }) { Text("Odpojit") }
                TextButton({ confirm.ask("Zapomenout telefon ${raw(pn)}?", "Pro další připojení ho bude potřeba znovu spárovat.") {
                    actions.run("btrx-rm", "Zapomenuto", onDone = reload) { g.api.media("bt_receiver_forget", mac, cls = UNSAFE) } } }) { Text("Zapomenout") }
            } }
        }
        confirm.Dialog()
    }
}

@Composable
private fun SpotifyCard(cfg: JsonObject, actions: Actions) {
    val g = LocalGraph.current
    val sp = cfg["spotify"].obj
    var en by remember { mutableStateOf(sp?.get("enabled").bool == true) }
    var name by remember { mutableStateOf(sp?.get("name").str ?: "rpicore") }
    var br by remember { mutableIntStateOf(sp?.get("bitrate").int ?: 320) }
    SectionCard("Spotify Connect", Icons.Default.MusicNote, need = listOf(SETUP)) {
        ToggleRow("Spotify Connect", en, { en = it }, "V aplikaci Spotify se objeví jako „${raw(name)}“.")
        Field("Název zařízení", name, { name = it })
        if (sp?.get("engine").str == "soloist")
            Note("Spotify Soloist kvalitu nevolí – řídí ji aplikace Spotify (Nastavení › Kvalita zvuku, u Premium až Lossless).")
        else Choice("Datový tok (librespot)", listOf(96 to "96 kb/s – úsporná", 160 to "160 kb/s – normální", 320 to "320 kb/s – velmi vysoká"), br) { br = it }
        Button(onClick = { actions.run("sp", "Uloženo – restartuj modul Média") { g.api.setConfig("media", mapOf("spotify.enabled" to en, "spotify.name" to name, "spotify.bitrate" to br)) } }) { Text("Uložit") }
    }
}

@Composable
private fun SpotifyEngineCard(actions: Actions) {
    val g = LocalGraph.current
    val st = rememberLoad("spengine") { g.api.media("spotify_engines").obj }
    val sem = LocalSemantic.current
    SectionCard("Program pro Spotify Connect", Icons.Default.MusicNote, need = listOf(PLAY, SETUP)) {
        val d = st.data
        if (d == null) { Text(st.error ?: "Načítám…", style = MaterialTheme.typography.bodySmall); return@SectionCard }
        val mixOk = d["mix"]["available"].bool == true
        val so = d["soloist"]
        val soOk = so["available"].bool == true
        var engine by remember(d) { mutableStateOf(d["engine"].str ?: "official") }
        var mode by remember(d) { mutableStateOf(d["mix_mode"].str ?: "auto") }
        var key by remember { mutableStateOf("") }
        val running = d["running"].str
        Badge(when (running) { "mix" -> "běží neoficiální Mix"; "soloist" -> "běží Spotify Soloist"; "official" -> "běží librespot"; else -> "neběží" },
            if (running != null) sem.ok else sem.muted)
        Choice("Program", buildList {
            add("official" to "librespot – oficiální (raspotify)")
            add("soloist" to "Spotify Soloist – oficiální od Spotify")
            if (mixOk) add("mix" to "librespot – neoficiální, Mix přechody")
        }, engine) { engine = it }
        if (engine == "mix") Choice("Přechody", listOf(
            "auto" to "Jen mixované playlisty", "force-auto" to "U všech playlistů", "off" to "Bez přechodů"), mode) { mode = it }
        val soText = when {
            !soOk -> "nenainstalovaný"
            so["expired"].bool == true -> "platnost buildu vypršela – aktualizuj"
            else -> (so["version"].str ?: "nainstalovaný") + if (so["has_key"].bool == true) " · klíč uložený" else " · chybí API klíč"
        }
        Text("librespot: ${d["official"]["version"].str ?: "nenainstalováno"}" + (if (mixOk) "\nMix: ${d["mix"]["version"].str}" else "") + "\nSoloist: $soText",
            style = MaterialTheme.typography.bodySmall)
        Button(onClick = { actions.run("speng", "Přepnuto – Spotify Connect se restartuje", onDone = { delay(6000); st.reload() }) {
            g.api.media("set_spotify_engine", engine, if (engine == "mix") mode else null, cls = IDEM) } }) { Text("Přepnout") }
        if (engine == "soloist" || soOk) {
            Note("Spotify Soloist je oficiální klient od Spotify. Potřebuje osobní API klíč z developer.spotify.com › Dashboard › Spotify Soloist API Key (účet s Premium). Build platí 90 dní, pak ho aktualizuj.")
            Only(SETUP) { Field("API klíč Soloist", key, { key = it.trim() }, placeholder = if (so["has_key"].bool == true) "uložený – vyplň jen pro změnu" else "vlož klíč", password = true) }
            Buttons {
                Only(SETUP) { OutlinedButton(enabled = key.isNotEmpty(), onClick = { actions.run("sokey", "Klíč uložen", onDone = { key = ""; st.reload() }) {
                    g.api.media("set_soloist_key", key, cls = IDEM) } }) { Text("Uložit klíč") } }
                Only(Perm.CONSOLE) { FilledTonalButton(onClick = { actions.run("soinst", "Spotify Soloist nainstalován", onDone = { st.reload() }) {
                    g.api.media("soloist_install", cls = IDEM, timeoutMs = 180_000) } }) { Text(if (soOk) "Aktualizovat" else "Stáhnout") } }
            }
        }
        Note("Přepnutí krátce přeruší hraní, v aplikaci Spotify pak znovu vyber zařízení.", NoteKind.WARN)
    }
}

@Composable
private fun MpdCard(cfg: JsonObject, running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    val mpd = cfg["mpd"].obj
    var dir by remember { mutableStateOf(mpd?.get("music_dir").str ?: "~/Music") }
    var port by remember { mutableStateOf(mpd?.get("port").str ?: "6600") }
    SectionCard("MPD knihovna", Icons.Default.Storage, need = listOf(Perm.CONSOLE)) {
        Field("Složka s hudbou", dir, { dir = it })
        Field("Port", port, { port = it.filter(Char::isDigit) }, number = true)
        Buttons {
            Button(onClick = { actions.run("mpd", "Uloženo – restartuj modul Média") { g.api.setConfig("media", mapOf("mpd.music_dir" to dir, "mpd.port" to (port.toIntOrNull() ?: 6600.also { port = "$it" }))) } }) { Text("Uložit") }
            if (running) Only(PLAY) { OutlinedButton(onClick = { actions.run("libupd", "Knihovna se aktualizuje") { g.api.media("update_library", cls = IDEM) } }) { Text("Přeskenovat") } }
        }
    }
}

@Composable
private fun CastReceiverCard(cfg: JsonObject, actions: Actions) {
    val g = LocalGraph.current
    val st = rememberLoad("castrx", pollMs = 10_000) { g.api.media("cast_receiver_status").obj }
    var name by remember { mutableStateOf(cfg["cast_receiver"]["name"].str ?: "rpicore Speaker") }
    val sem = LocalSemantic.current
    val setup = may(SETUP)
    SectionCard("Cast přijímač (experimentální)", Icons.Default.Cast, need = listOf(PLAY, SETUP)) {
        Note("go2rtc umí Cast jen omezeně – Google Home ho nemusí nabídnout jako reproduktor. Pro hudbu z telefonu je spolehlivější Spotify Connect.", NoteKind.WARN)
        st.data?.let { d ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(if (d["running"].bool == true) "běží" else "zastaveno", if (d["running"].bool == true) sem.ok else sem.muted)
                Spacer(Modifier.width(8.dp))
                Text(if (d["installed"].bool == true) "go2rtc nainstalováno" else "go2rtc NENÍ nainstalováno", style = MaterialTheme.typography.bodySmall)
            }
        }
        Field("Název přijímače", name, { name = it }, enabled = setup)
        Buttons { Only(PLAY) {
            FilledTonalButton(onClick = { actions.run("crx", "Přijímač spuštěn", onDone = { delay(800); st.reload() }) {
                if (setup && name.isNotBlank()) g.api.setConfig("media", mapOf("cast_receiver.name" to name.trim()))
                g.api.media("cast_receiver_start", cls = IDEM) } }) { Text("Spustit") }
            OutlinedButton(onClick = { actions.run("crx", "Přijímač zastaven", onDone = { delay(500); st.reload() }) { g.api.media("cast_receiver_stop", cls = IDEM) } }) { Text("Zastavit") }
        } }
    }
}
