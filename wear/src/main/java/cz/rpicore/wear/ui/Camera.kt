package cz.rpicore.wear.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.History
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.Text
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.EndpointId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CameraScreen(go: (String) -> Unit) {
    val g = LocalGraph.current
    PollStatus(10_000)
    val s by g.server.status.collectAsStateWithLifecycle()
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val actions = rememberActions()
    val running = s?.running("camera") == true
    val canView = s?.can(Perm.VIEW_STREAM) != false
    val info = rememberLoad(running) { if (running) g.api.cameraStatus().obj else null }
    val mode = info.data?.get("mode").str ?: "away"
    val recording = info.data?.get("is_recording").bool == true

    ListScreen {
        item { Header("Kamera") }
        if (s != null && !running) { item { Note("Kamera není spuštěná") }; return@ListScreen }
        item {
            when {
                mode == "home" -> Note("Režim Doma – kamera je neaktivní")
                !canView -> Note("Nemáš oprávnění k obrazu")
                else -> LivePreview(Modifier.fillMaxWidth().padding(horizontal = 6.dp).aspectRatio(4 / 3f).clip(RoundedCornerShape(16.dp))
                    .clickable { go("camlive") })
            }
        }
        if (mode != "home" && canView) item { Note("Klepni na obraz pro celou obrazovku") }
        if (s?.can(Perm.FILES_VIEW) != false) item { NavButton("Historie pohybu", Icons.Default.History) { go("motion") } }
        if (s?.can(Perm.MOTION) != false) item {
            val away = mode != "home"
            ActionButton(if (away) "Režim: Pryč" else "Režim: Doma", if (away) Icons.Default.Shield else Icons.Default.Home,
                enabled = !actions.isBusy("mode"), secondary = "Klepnutím přepneš na " + if (away) "Doma" else "Pryč") {
                actions.run("mode", if (away) "Doma" else "Pryč", onDone = { info.reload() }) { g.api.cameraMode(if (away) "home" else "away") }
            }
        }
        if (s?.can(Perm.SNAPSHOT) != false) item {
            ActionButton("Uložit snímek", Icons.Default.PhotoCamera, enabled = !actions.isBusy("snap")) {
                actions.run("snap", "Snímek uložen") { g.api.snapshot() }
            }
        }
        if (s?.can(Perm.RECORDING) != false) {
            item {
                ActionButton("Uložit klip", Icons.Default.VideoFile, enabled = !actions.isBusy("clip")) {
                    actions.run("clip", "Ukládám klip") { g.api.saveClip() }
                }
            }
            item {
                ActionButton(if (recording) "Zastavit nahrávání" else "Nahrávat", if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    enabled = !actions.isBusy("rec"), primary = recording) {
                    actions.run("rec", if (recording) "Uloženo" else "Nahrávám", onDone = { info.reload() }) { g.api.record(!recording) }
                }
            }
        }
        info.error?.let { item { Note(it) } }
    }
}
