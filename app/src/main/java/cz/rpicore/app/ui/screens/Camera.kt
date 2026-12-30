package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.fieldColors
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.LocalMay
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.Only
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.SegmentedButton
import cz.rpicore.app.ui.guard.Slider
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Kdo smí měnit nastavení kamery. */
private val SETUP = listOf("config:camera")

@Composable
fun CameraScreen() {
    StatusLease(5_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader("camera", s, actions)
    val st = s ?: return
    if (!st.sees("camera")) { LockedCard(Perm.VIEW_STREAM); return }
    val running = st.running("camera")
    val look = st.can("read:camera")
    val info = rememberLoad(running, pollMs = 5_000, enabled = running && (look || st.can(Perm.VIEW_STREAM))) { g.api.cameraStatus().obj ?: JsonObject(emptyMap()) }
    val cfgL = rememberLoad("cfg", enabled = look) { g.api.config("camera").obj ?: JsonObject(emptyMap()) }
    val i = info.data
    val cfg = cfgL.data
    val mode = i?.get("mode").str ?: st.camera?.mode ?: cfg?.get("mode").str ?: "away"
    var filesKey by remember { mutableIntStateOf(0) }

    if (!running) SectionCard {
        Box(Modifier.fillMaxWidth().aspectRatio(16 / 9f), contentAlignment = Alignment.Center) { CamMessage("Kamera není spuštěná") }
        MobileDataBox(st.can(Perm.FILES_VIEW))
    }
    else if (st.can(Perm.VIEW_STREAM)) LiveCard(i, cfg, mode, st, actions, info) { filesKey++ }
    else LockedCard(Perm.VIEW_STREAM)

    if (st.can(Perm.FILES_VIEW)) RecordingsCard(filesKey, actions, MotionSetup.of(i?.get("config")?.get("motion").obj ?: cfg?.get("motion").obj))
    if (cfg != null) { key(cfgL.version) { MotionCard(cfg, actions); AudioCard(cfg, i, running, mode, actions) } }
    if (cfg != null && running) ImageCard(cfg, i, actions)
    if (cfg != null) key(cfgL.version) { CameraSettings(cfg, actions) }
}

/** Co smí kamera stahovat přes mobilní data; na Wi-Fi se neukazuje. */
@Composable
private fun MobileDataBox(files: Boolean) {
    val g = LocalGraph.current
    val net by g.endpoints.state.collectAsStateWithLifecycle()
    val st by g.settings.flow.collectAsStateWithLifecycle()
    if (!net.net.mobile) return
    fun set(t: (cz.rpicore.app.core.data.AppSettings) -> cz.rpicore.app.core.data.AppSettings) { g.scope.launch { g.settings.update(t) } }
    Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.SignalCellularAlt, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Jsi na mobilních datech", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ToggleRow("Šetřit data", st.mobileSaver, { v -> set { it.copy(mobileSaver = v) } }, "Obraz a záznamy v trochu nižší kvalitě, asi čtvrtina dat.")
            if (files) ToggleRow("Přednačítat záznamy", st.mobilePreload, { v -> set { it.copy(mobilePreload = v) } }, "2 předchozí a 2 další, ať se přepínají hned.")
        }
    }
}

@Composable
private fun LiveCard(i: JsonObject?, cfg: JsonObject?, mode: String, status: Status, actions: Actions, info: Loadable<JsonObject>, onFilesChanged: () -> Unit) {
    val canMotion = status.can(Perm.MOTION); val canRec = status.can(Perm.RECORDING)
    val problem = status.camera?.problem
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val net by g.endpoints.state.collectAsStateWithLifecycle()
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val stream = "/rpicore/videostream/mjpeg" + if (net.net.mobile && st.mobileSaver) "?q=low" else ""
    var full by remember { mutableStateOf(false) }
    val video = rememberLiveVideo(stream, on = mode != "home", full)
    val zoom = remember { Zoom() }
    var listen by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { listen?.release() } }
    val talk = rememberTalk(actions)
    // Při mluvení se kamera neposlouchá, jinak by se hlas vracel; zvuk z ní jde se zpožděním, proto ještě chvíli potom.
    LaunchedEffect(talk.state == Talk.State.OFF, listen) {
        if (talk.state == Talk.State.OFF && listen?.volume == 0f) delay(2_000)
        listen?.volume = if (talk.state == Talk.State.OFF) 1f else 0f
    }
    val recording = i?.get("is_recording").bool == true
    // The clip is finished some time after its last second: say so and show it among the recordings.
    var clips by remember { mutableIntStateOf(0) }
    LaunchedEffect(clips) {
        if (clips > 0) repeat(150) {
            delay(2_000)
            val r = runCatching { g.api.call("camera", "clip_status") }.getOrNull() ?: return@LaunchedEffect
            if (r["active"].bool != true) { delay(2_000); actions.toast("Klip uložen"); onFilesChanged(); return@LaunchedEffect }
        }
    }
    val audioOn = i?.get("audio")?.get("enabled").bool == true || cfg?.get("audio")?.get("enabled").bool == true

    SectionCard("Živý obraz", Icons.Default.Videocam, actions = {
        SingleChoiceSegmentedButtonRow {
            SegmentedButton(mode == "away", { actions.run("mode", "Kamera: Pryč (aktivní)", onDone = { info.reload() }) { g.api.cameraMode("away") } },
                SegmentedButtonDefaults.itemShape(0, 2), enabled = canMotion, icon = {}) { Text("Pryč") }
            SegmentedButton(mode == "home", { actions.run("mode", "Kamera: Doma (neaktivní)", onDone = { info.reload() }) { g.api.cameraMode("home") } },
                SegmentedButtonDefaults.itemShape(1, 2), enabled = canMotion, icon = {}) { Text("Doma") }
        }
    }) {
        val box = Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(MaterialTheme.shapes.medium)
        if (mode == "home") CamBox("Režim Doma – kamera je neaktivní.", box)
        else ZoomBox(zoom, box.shows(video), "Celá obrazovka", { full = true }) { LivePicture(video, problem, zoom) }
        // starší server interkom nemá a v hlášení o kameře o něm nic není
        if (i?.get("intercom").obj != null && status.can(Perm.TALK)) TalkButton(talk, actions)
        MobileDataBox(status.can(Perm.FILES_VIEW))
        Buttons {
            if (mode != "home") OutlinedButton(onClick = { full = true }) { Icon(Icons.Default.Fullscreen, null); cz.rpicore.app.ui.components.Gap(); Text("Celá obrazovka") }
            if (audioOn) OutlinedButton(onClick = {
                if (listen != null) { listen?.release(); listen = null }
                else listen = buildPlayer(ctx, g, "/rpicore/audio").also { if (it == null) actions.toast("Server není dostupný") }
            }) { Icon(if (listen != null) Icons.Default.VolumeOff else Icons.Default.VolumeUp, null); cz.rpicore.app.ui.components.Gap(); Text(if (listen != null) "Ztlumit" else "Poslech") }
            if (status.can(Perm.SNAPSHOT)) OutlinedButton(enabled = !actions.isBusy("snap"), onClick = { actions.run("snap", "Snímek uložen", onDone = { onFilesChanged() }) { g.api.snapshot() } }) {
                Icon(Icons.Default.PhotoCamera, null); cz.rpicore.app.ui.components.Gap(); Text("Snímek") }
            if (canRec) OutlinedButton(enabled = !actions.isBusy("clip"), onClick = { actions.run("clip", "Ukládám klip…", onDone = { clips++ }) { g.api.saveClip() } }) {
                Icon(Icons.Default.VideoFile, null); cz.rpicore.app.ui.components.Gap(); Text("Uložit klip") }
            if (canRec) Button(enabled = !actions.isBusy("rec"), colors = if (recording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                onClick = { actions.run("rec", if (recording) "Nahrávání uloženo" else "Nahrávám…", onDone = { info.reload(); onFilesChanged() }) { g.api.record(!recording) } }) {
                Icon(if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord, null); cz.rpicore.app.ui.components.Gap(); Text(if (recording) "Zastavit nahrávání" else "Nahrávat") }
            // jen v živém obraze; snímky a záznamy mají svůj vypínač v kartě Obraz (starší server je nerozlišuje)
            i?.get("timestamp")?.get("live").bool?.takeIf { mode != "home" && status.can(Perm.ADMIN) }?.let { live ->
                val on = remember(live) { Saved(live) }
                FilterChip(on.value, { actions.save(on, !on.value) { g.api.setConfig("camera", mapOf("timestamp_live" to it)); info.refresh() } }, { Text("Čas v obraze") },
                    leadingIcon = { Icon(if (on.value) Icons.Default.Check else Icons.Default.Schedule, null, Modifier.size(18.dp)) })
            }
        }
        val res = i?.get("resolution").str ?: cfg?.get("resolution").arr?.joinToString("x") { it.str.orEmpty() } ?: "640x480"
        Text(listOfNotNull(res, "${i?.get("fps").str ?: cfg?.get("fps").str ?: 15} fps", "náhled ${i?.get("preview_fps").str ?: cfg?.get("preview_fps").str ?: 5} fps",
            i?.get("motion_count").int?.takeIf { it > 0 }?.let { "pohyb ${it}×" }).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        i?.get("resolution_note").str?.let { Note(it, NoteKind.WARN) }
    }
    if (full) FullScreen({ full = false }) { onTap ->
        val big = remember { Zoom() }
        ZoomBox(big, Modifier.fillMaxSize(), "Ovládání", onTap) { LivePicture(video, problem, big) }
    }
}

@Composable
private fun MotionCard(cfg: JsonObject, actions: Actions) {
    val g = LocalGraph.current
    val mot = cfg["motion"].obj
    val clip = cfg["clips"].obj
    fun save(k: String, s: Saved<Boolean>, on: Boolean) = actions.save(s, on) { g.api.setConfig("camera", mapOf(k to it)) }
    val en = remember { Saved(mot?.get("enabled").bool == true) }
    val rec = remember { Saved(mot?.get("record").bool == true) }
    val sens = remember { Saved((mot?.get("sensitivity").int ?: 25).toFloat()) }
    var cd by remember { mutableStateOf((mot?.get("cooldown").int ?: 5).toString()) }
    var pre by remember { mutableStateOf((clip?.get("pre_seconds").int ?: 15).toString()) }
    var post by remember { mutableStateOf((clip?.get("post_seconds").int ?: 15).toString()) }
    SectionCard("Detekce pohybu", Icons.Default.Sensors, need = SETUP) {
        ToggleRow("Detekce pohybu", en.value, { save("motion.enabled", en, it) }, "Při pohybu uloží snímek a pošle událost camera.motion.")
        ToggleRow("Při pohybu uložit videoklip", rec.value, { save("motion.record", rec, it) }, "Klip začne $pre s před pohybem. Další pohyb klip prodlouží.")
        Text("Citlivost: ${sens.value.toInt()} (vyšší = reaguje na menší změny)", style = MaterialTheme.typography.bodyMedium)
        Slider(sens.value, { sens.value = it }, valueRange = 5f..100f,
            onValueChangeFinished = { actions.save(sens) { g.api.setConfig("camera", mapOf("motion.sensitivity" to it.toInt())) } })
        Field("Prodleva mezi upozorněními (s)", cd, { cd = it.filter(Char::isDigit) }, number = true)
        Field("Klip – sekund před", pre, { pre = it.filter(Char::isDigit) }, number = true, hint = "0–60, drží se v paměti RPi.")
        Field("Klip – sekund po", post, { post = it.filter(Char::isDigit) }, number = true, hint = "1–120")
        OutlinedButton(onClick = {
            val c = (cd.toIntOrNull() ?: 5).coerceIn(1, 86_400); val a = (pre.toIntOrNull() ?: 15).coerceIn(0, 60); val b = (post.toIntOrNull() ?: 15).coerceIn(1, 120)
            cd = "$c"; pre = "$a"; post = "$b"          // show what is really saved
            actions.run("cfg:clips", "Uloženo", refresh = false) {
                g.api.setConfig("camera", mapOf("motion.cooldown" to c, "clips.pre_seconds" to a, "clips.post_seconds" to b))
            }
        }) { Text("Uložit časy") }
        ZonesRow(mot?.get("zones"), cfg["resolution"], actions)
        Note("Klip jde spustit i z automatizace akcí camera:clip (nebo camera:clip:60 = 60 s po), třeba při krmení.")
    }
}

@Composable
private fun AudioCard(cfg: JsonObject, i: JsonObject?, running: Boolean, mode: String, actions: Actions) {
    val g = LocalGraph.current
    val aud = cfg["audio"].obj
    val ast = i?.get("audio").obj
    val en = remember { Saved(aud?.get("enabled").bool == true) }
    val gain = remember { Saved((aud?.get("gain").int ?: 70).toFloat()) }
    SectionCard("Zvuk", Icons.Default.Mic, need = SETUP) {
        ToggleRow("Mikrofon kamery", en.value, { on -> actions.save(en, on, refresh = true) { g.api.setConfig("camera", mapOf("audio.enabled" to it)) } },
            "Živý poslech a zvuk v klipech i ručním nahrávání. Vytíží asi 30 % jednoho jádra RPi.")
        Text("Citlivost mikrofonu: ${gain.value.toInt()} %", style = MaterialTheme.typography.bodyMedium)
        Slider(gain.value, { gain.value = it }, valueRange = 0f..100f,
            onValueChangeFinished = { actions.save(gain) { g.api.setConfig("camera", mapOf("audio.gain" to it.toInt())) } })
        if (running) Note(if (mode == "home") "V režimu Doma je mikrofon vypnutý." else when {
            ast?.get("running").bool == true -> "Mikrofon běží (${raw(ast["device"].str)})" + (ast["listeners"].int?.takeIf { it > 0 }?.let { " · poslouchá $it" } ?: "")
            ast?.get("error").str != null -> ast!!["error"].str!!
            en.value -> "Mikrofon se spouští…"
            else -> "Mikrofon je vypnutý."
        })
        if (i?.get("intercom").obj != null) SpeakerChoice(actions)
    }
}

/** Obraz kamery: datum a čas, ostření, expozice, jas, kontrast, frekvence sítě – uloží se a hned použijí. */
@Composable
private fun ImageCard(cfg: JsonObject, i: JsonObject?, actions: Actions) {
    val g = LocalGraph.current
    val load = rememberLoad("camctl") { g.api.cameraControls().obj ?: JsonObject(emptyMap()) }
    val stamp = i?.get("timestamp").obj               // starší server ho neumí
    val d = load.data ?: return
    val h = d["controls"].obj ?: JsonObject(emptyMap())
    val c = d["config"].obj ?: JsonObject(emptyMap())
    fun range(name: String) = h[name].obj?.let { (it["min"].int ?: 0)..(it["max"].int ?: 0) }
    val stampOn = remember(cfg) { Saved(cfg["timestamp"].bool == true) }
    val scope = rememberAppScope()
    val pump = remember { ControlPump(scope, { v, s -> g.api.setCameraControls(v, s).obj?.get("errors").obj?.keys.orEmpty() }, actions::toast) }
    key(load.version) {
        val fa = remember { ImageControl("focus_auto", c["focus_auto"].bool != false, pump) }
        val focus = remember { ImageControl("focus", (c["focus"].int ?: 0).toFloat(), pump) { it.toInt() } }
        val ea = remember { ImageControl("exposure_auto", c["exposure_auto"].bool != false, pump) }
        val exR = range("exposure_time_absolute")
        val exMin = (exR?.first ?: 2).coerceAtLeast(1).toFloat(); val exMax = (exR?.last ?: 5000).toFloat()
        // logaritmicky: 0..1 → exMin..exMax (krátké časy by lineárně nešly nastavit)
        fun exVal(p: Float) = (exMin * Math.pow((exMax / exMin).toDouble(), p.toDouble())).toInt()
        fun exPos(v: Int) = (Math.log(v.coerceAtLeast(exMin.toInt()) / exMin.toDouble()) / Math.log((exMax / exMin).toDouble())).toFloat()
        val exP = remember { ImageControl("exposure", exPos(c["exposure"].int ?: 156), pump) { exVal(it) } }
        val bri = remember { ImageControl("brightness", (c["brightness"].int ?: 0).toFloat(), pump) { it.toInt() } }
        val con = remember { ImageControl("contrast", (c["contrast"].int ?: 128).toFloat(), pump) { it.toInt() } }
        val pl = remember { ImageControl("power_line", c["power_line"].int ?: 50, pump) }
        SectionCard("Obraz", Icons.Default.Tune, need = SETUP) {
            if (stamp != null) {
                Only(Perm.ADMIN) {
                    ToggleRow("Datum a čas v záznamech", stampOn.value, { on -> actions.save(stampOn, on) { g.api.setConfig("camera", mapOf("timestamp" to it)) } },
                        "Štítek vlevo dole přímo v obraze snímků, klipů a nahrávek. Živý obraz má svůj vypínač přímo u sebe. Obojí mění jen Admin.")
                }
                if (stampOn.value && stamp["supported"].bool == false) Note("Do obrazu téhle kamery se datum a čas vložit nedá.", NoteKind.WARN)
            }
            d["error"].str?.let { Note(it, NoteKind.ERR) }
            if (h.containsKey("focus_automatic_continuous")) ToggleRow("Automatické ostření", fa.value, { fa.save(it) }, "Vypni a zaostři ručně, když kamera „pumpuje“.")
            range("focus_absolute")?.let { r ->
                Text("Ostření: ${focus.value.toInt()} (nízko = daleko)", style = MaterialTheme.typography.bodyMedium, color = if (fa.value) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Slider(focus.value, { focus.live(it) }, enabled = !fa.value, valueRange = r.first.toFloat()..r.last.toFloat(), onValueChangeFinished = { focus.save() })
            }
            if (h.containsKey("auto_exposure")) ToggleRow("Automatická expozice", ea.value, { ea.save(it) }, "Ruční expozice drží stálý jas; dlouhá ubírá fps.")
            if (exR != null) {
                val v = exVal(exP.value)
                Text("Expozice: ${if (v < 100) "%.1f".format(I18n.locale, v / 10.0) else "${v / 10}"} ms (delší = světlejší)", style = MaterialTheme.typography.bodyMedium,
                    color = if (ea.value) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Slider(exP.value, { exP.live(it) }, enabled = !ea.value, onValueChangeFinished = { exP.save() })
            }
            range("brightness")?.let { r ->
                Text("Jas: ${bri.value.toInt()}", style = MaterialTheme.typography.bodyMedium)
                Slider(bri.value, { bri.live(it) }, valueRange = r.first.toFloat()..r.last.toFloat(), onValueChangeFinished = { bri.save() })
            }
            range("contrast")?.let { r ->
                Text("Kontrast: ${con.value.toInt()}", style = MaterialTheme.typography.bodyMedium)
                Slider(con.value, { con.live(it) }, valueRange = r.first.toFloat()..r.last.toFloat(), onValueChangeFinished = { con.save() })
            }
            if (h.containsKey("power_line_frequency")) Choice("Frekvence sítě (proti blikání)", listOf(50 to "50 Hz (Evropa)", 60 to "60 Hz", 0 to "Vypnuto"), pl.value) { pl.save(it) }
            OutlinedButton(onClick = {
                pump.push(mapOf("focus_auto" to true, "exposure_auto" to true, "brightness" to 0, "contrast" to 128, "power_line" to 50), save = true) { ok -> if (ok) load.reload() }
            }) {
                Icon(Icons.Default.Refresh, null); cz.rpicore.app.ui.components.Gap(); Text("Výchozí")
            }
        }
    }
}

@Composable
private fun rememberSaveableString(init: String) = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(init) }

@Composable
private fun CameraSettings(cfg: JsonObject, actions: Actions) {
    val g = LocalGraph.current
    var dev by remember { mutableStateOf(cfg["device"].str ?: "0") }
    var port by remember { mutableStateOf(cfg["stream_port"].str ?: "8080") }
    var res by remember { mutableStateOf(cfg["resolution"].arr?.joinToString("x") { it.str.orEmpty() } ?: "640x480") }
    var fps by remember { mutableIntStateOf(cfg["fps"].int ?: 15) }
    var pfps by remember { mutableIntStateOf(cfg["preview_fps"].int ?: 5) }
    var seg by remember { mutableStateOf(cfg["segment_minutes"].str ?: "10") }
    var ret by remember { mutableStateOf(cfg["retention_days"].str ?: "7") }
    var rdir by remember { mutableStateOf(cfg["record_dir"].str ?: "~/recordings") }
    var sdir by remember { mutableStateOf(cfg["snapshot_dir"].str ?: "~/snapshots") }
    var rec by remember { mutableStateOf(cfg["record"].bool != false) }
    SectionCard("Nastavení kamery", Icons.Default.Tune, need = SETUP) {
        Field("Zařízení (/dev/videoX)", dev, { dev = it.filter(Char::isDigit) }, number = true)
        Field("Port streamu", port, { port = it.filter(Char::isDigit) }, number = true)
        Choice("Rozlišení", listOf("640x480" to "640×480 (doporučeno)", "1280x720" to "1280×720 HD", "1920x1080" to "1920×1080 Full HD"), res) { res = it }
        Text("Na Pi Zero 2 W může vyšší rozlišení Pi zamrazit, zkoušej ho jen doma. Když se to stane, kamera se sama vrátí na 640×480.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Choice("FPS záznamu", listOf(10, 15, 20, 25, 30).map { it to "$it" }, fps) { fps = it }
        Choice("FPS náhledu (méně = nižší zátěž)", listOf(2, 3, 5, 10, 15).map { it to "$it" }, pfps) { pfps = it }
        Field("Délka segmentu (min)", seg, { seg = it.filter(Char::isDigit) }, number = true)
        Field("Mazat po (dnech)", ret, { ret = it.filter(Char::isDigit) }, number = true, hint = "0 = nikdy nemazat")
        Field("Složka nahrávek", rdir, { rdir = it }, enabled = may(Perm.CONSOLE))
        Field("Složka snímků", sdir, { sdir = it }, enabled = may(Perm.CONSOLE))
        ToggleRow("Nepřetržité nahrávání", rec, { rec = it }, "Ukládá záznam po segmentech (vyžaduje kameru s MJPEG výstupem).")
        Button(onClick = {
            val (w, h) = res.split("x").map { it.toInt() }
            actions.run("camcfg", "Uloženo – projeví se po restartu modulu") {
                g.api.setConfig("camera", mapOf("device" to (dev.toIntOrNull() ?: 0.also { dev = "$it" }), "stream_port" to (port.toIntOrNull() ?: 8080.also { port = "$it" }), "resolution" to listOf(w, h),
                    "fps" to fps, "preview_fps" to pfps, "segment_minutes" to (seg.toIntOrNull() ?: 10.also { seg = "$it" }), "retention_days" to (ret.toIntOrNull() ?: 7.also { ret = "$it" }),
                    "record_dir" to rdir, "snapshot_dir" to sdir, "record" to rec))
            }
        }) { Text("Uložit") }
    }
}

/** Výběr z možností (náhrada `<select>`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Choice(label: String, options: List<Pair<T, String>>, value: T, enabled: Boolean = true, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val on = enabled && LocalMay.current
    ExposedDropdownMenuBox(open, { if (on) open = it }) {
        OutlinedTextField(tr(options.firstOrNull { it.first == value }?.second ?: value.toString()), {}, readOnly = true, enabled = on, colors = fieldColors(),
            label = { Text(label) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable))
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { (v, l) -> DropdownMenuItem({ Text(l) }, { onChange(v); open = false }) }
        }
    }
}
