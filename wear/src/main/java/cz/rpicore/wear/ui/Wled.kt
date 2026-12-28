package cz.rpicore.wear.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import cz.rpicore.app.core.json.arr
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Slider
import androidx.wear.compose.material3.SwitchButton
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.jsonObjectOf
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.json.str
import kotlinx.serialization.json.JsonObject

@Composable
fun WledScreen() {
    val g = LocalGraph.current
    val actions = rememberActions()
    val si = rememberLoad("si") { g.wled.get("/json/si").obj ?: JsonObject(emptyMap()) }
    val presets = rememberLoad("ps") {
        (g.wled.get("/presets.json").obj ?: JsonObject(emptyMap())).mapNotNull { (id, v) ->
            val n = v.obj?.get("n").str ?: return@mapNotNull null
            id.toIntOrNull()?.takeIf { it > 0 }?.let { it to n }
        }.sortedBy { it.first }
    }
    val state = si.data?.get("state").obj
    var bri by remember { mutableStateOf(128) }
    fun fromStrip() { state?.get("bri").int?.let { bri = it } }
    // Dokud je další změna na cestě, neskákat zpátky na to, co pásek hlásil před ní.
    LaunchedEffect(state) { if (!actions.isBusy("bri")) fromStrip() }
    /** Jas a barva: rychlá klepnutí za sebou se sloučí, platí poslední. */
    fun adjust(key: String, body: JsonObject, onFail: () -> Unit = {}) =
        actions.latest(key, body, onDone = { si.reload() }, onFail = onFail) { g.wled.post("/json/state", it) }
    fun send(key: String, body: JsonObject, ok: String? = null) =
        actions.run(key, ok, onDone = { si.reload() }) { g.wled.post("/json/state", body) }
    ListScreen {
        item { Header(si.data?.get("info")?.get("name").str?.let { raw(it) } ?: "WLED") }
        when {
            si.data == null && si.error != null -> { item { ErrorBox(si.error) { si.reload() } }; return@ListScreen }
            si.data == null -> { item { Spinner() }; return@ListScreen }
        }
        val on = state?.get("on").bool == true
        item {
            SwitchButton(checked = on, onCheckedChange = { send("on", jsonObjectOf("on" to it)) }, modifier = Modifier.fillMaxWidth(),
                label = { Text(if (on) "Zapnuto" else "Vypnuto") }, secondaryLabel = { Text("Jas ${bri * 100 / 255} %") })
        }
        item {
            // 8 kroků po 32; posílá se po každé změně (WLED je rychlý a hodnota je absolutní).
            Slider(value = bri, onValueChange = { v -> bri = v.coerceIn(1, 255); adjust("bri", jsonObjectOf("bri" to bri, "on" to true), ::fromStrip) },
                valueProgression = IntProgression.fromClosedRange(1, 255, 32),
                decreaseIcon = { Icon(Icons.Default.Remove, "Méně") }, increaseIcon = { Icon(Icons.Default.Add, "Více") })
        }
        // Barvy: nastaví první barvu segmentu a efekt „Solid“ (jinak by třeba duha barvu ignorovala).
        val curCol = state?.get("seg")?.get(0)?.get("col")?.get(0)?.arr?.mapNotNull { it.int }
        item { Header("Barva") }
        SWATCHES.chunked(4).forEach { row ->
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEach { (name, rgb) ->
                        val sel = curCol != null && curCol.size >= 3 && curCol.take(3) == rgb
                        Box(Modifier.size(40.dp).clip(CircleShape).background(Color(rgb[0], rgb[1], rgb[2]))
                            .border(if (sel) 3.dp else 1.dp, if (sel) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.3f), CircleShape)
                            .semantics { contentDescription = name }
                            .clickable { adjust("col", colorBody(rgb)) })
                    }
                }
            }
        }
        item {
            var hue by remember { mutableStateOf(0) }
            Slider(value = hue, onValueChange = { h -> hue = h; adjust("col", colorBody(hsv(h))) },
                valueProgression = IntProgression.fromClosedRange(0, 345, 15),
                decreaseIcon = { Icon(Icons.Default.Remove, "Odstín zpět") }, increaseIcon = { Icon(Icons.Default.Add, "Odstín dál") })
        }
        item { Note("Posuvník mění odstín po 15°") }
        val cur = state?.get("ps").int
        if (presets.data.orEmpty().isNotEmpty()) item { Header("Předvolby") }
        presets.data.orEmpty().forEach { (id, name) ->
            item { ActionButton(raw(name), Icons.Default.AutoAwesome, primary = id == cur) { send("ps", jsonObjectOf("ps" to id, "on" to true), raw(name)) } }
        }
    }
}

private val SWATCHES = listOf(
    "Teplá bílá" to listOf(255, 170, 90), "Bílá" to listOf(255, 255, 255), "Červená" to listOf(255, 0, 0), "Oranžová" to listOf(255, 100, 0),
    "Žlutá" to listOf(255, 200, 0), "Zelená" to listOf(0, 255, 0), "Tyrkysová" to listOf(0, 255, 200), "Modrá" to listOf(0, 60, 255),
    "Fialová" to listOf(140, 0, 255), "Růžová" to listOf(255, 0, 140), "Azurová" to listOf(0, 180, 255), "Limetková" to listOf(150, 255, 0),
)

private fun colorBody(rgb: List<Int>): JsonObject = jsonObjectOf("on" to true, "seg" to listOf(mapOf("col" to listOf(rgb), "fx" to 0)))

private fun hsv(h: Int): List<Int> {
    val c = android.graphics.Color.HSVToColor(floatArrayOf(h.toFloat(), 1f, 1f))
    return listOf(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
}
