package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.RuleCommands
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.AssistChip
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.FilledTonalButton
import cz.rpicore.app.ui.guard.Free
import cz.rpicore.app.ui.guard.LocalMay
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.Switch
import cz.rpicore.app.ui.i18n.tr
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.serialization.json.JsonObject

// ---------------------------------------------------------------- Chytrá domácnost

private val SENSORS = mapOf("temperature" to "Teplota", "humidity" to "Vlhkost", "pressure" to "Tlak")

/** sensor.obyvak_teplota → "obyvak teplota"; names of the own sensors are known. */
private fun sensorName(id: String) = id.substringAfter('.').let { SENSORS[it] ?: raw(it.replace('_', ' ')) }

/** A number the way this language writes it, or a state such as "on". */
private fun sensorValue(v: String?): String = v?.toDoubleOrNull()?.let {
    java.text.NumberFormat.getInstance(cz.rpicore.app.core.i18n.I18n.locale).apply { maximumFractionDigits = 2 }.format(it) } ?: raw(v ?: "—")

private val SMARTHOME = listOf("config:smarthome")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartHomeScreen() = ConfigModulePage("smarthome") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val ha = cfg["ha"].obj; val sen = cfg["sensors"].obj; val mq = cfg["mqtt"].obj
    val overview = rememberLoad("ov", pollMs = 15_000, enabled = running) { g.api.call("smarthome", "get_overview").obj }
    val rules = rememberLoad("rules", enabled = running) { g.api.call("smarthome", "list_rules").objects() }
    val confirm = rememberConfirm()

    overview.data?.entries?.take(8)?.takeIf { it.isNotEmpty() }?.let { vals ->
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            vals.forEach { (k, v) ->
                SectionCard(modifier = Modifier.widthIn(min = 140.dp).weight(1f)) {
                    Text(sensorName(k), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${sensorValue(v["value"].str)} ${raw(v["unit"].str.orEmpty())}".trim(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    var haEn by remember { mutableStateOf(ha?.get("enabled").bool == true) }
    var url by remember { mutableStateOf(ha?.get("url").str ?: "http://homeassistant.local:8123") }
    var tok by remember { mutableStateOf(ha?.get("token").str.orEmpty()) }
    var ent by remember { mutableStateOf(ha?.get("entities").strings().joinToString("\n")) }
    SectionCard("Home Assistant", Icons.Default.Home, need = SMARTHOME) {
        ToggleRow("Propojení s Home Assistantem", haEn, { haEn = it })
        Field("URL", url, { url = it }, uri = true)
        Field("Long-lived token", tok, { tok = it }, password = true)
        Field("Sledované entity (jedna na řádek)", ent, { ent = it }, singleLine = false, placeholder = "sensor.obyvak_teplota", mono = true)
        Buttons {
            Button(onClick = { actions.run("ha", "Uloženo – restartuj modul") { g.api.setConfig("smarthome", mapOf("ha.enabled" to haEn, "ha.url" to url, "ha.token" to tok,
                "ha.entities" to ent.lines().map { it.trim() }.filter { it.isNotEmpty() })) } }) { Text("Uložit") }
            Free { OutlinedButton(onClick = { if (!running) actions.toast("Nejdřív spusť modul") else actions.run("hatest", "Home Assistant odpovídá ✓", refresh = false) { g.api.call("smarthome", "ha_get_state", "sun.sun", timeoutMs = 20_000) } }) { Text("Otestovat spojení") } }
        }
    }
    val dht = sen?.get("dht22").obj; val bmp = sen?.get("bmp280").obj
    val dhtEn = remember { Saved(dht?.get("enabled").bool == true) }
    val bmpEn = remember { Saved(bmp?.get("enabled").bool == true) }
    SectionCard("Lokální senzory", Icons.Default.Thermostat, need = SMARTHOME) {
        ToggleRow("DHT22 (teplota + vlhkost)", dhtEn.value, { on -> actions.save(dhtEn, on) { g.api.setConfig("smarthome", mapOf("sensors.dht22.enabled" to it)) } },
            "GPIO ${dht?.get("pin").str ?: "4"} · vyžaduje Adafruit_DHT")
        ToggleRow("BMP280 (teplota)", bmpEn.value, { on -> actions.save(bmpEn, on) { g.api.setConfig("smarthome", mapOf("sensors.bmp280.enabled" to it)) } },
            "I²C ${bmp?.get("i2c_address").str ?: "0x76"}")
        Note("Po změně restartuj modul.")
    }
    var mqEn by remember { mutableStateOf(mq?.get("enabled").bool == true) }
    var mh by remember { mutableStateOf(mq?.get("host").str ?: "localhost") }
    var mp by remember { mutableStateOf(mq?.get("port").str ?: "1883") }
    var mu by remember { mutableStateOf(mq?.get("username").str.orEmpty()) }
    var mpw by remember { mutableStateOf(mq?.get("password").str.orEmpty()) }
    SectionCard("MQTT", Icons.Default.Send, need = SMARTHOME) {
        ToggleRow("Publikovat do MQTT", mqEn, { mqEn = it }, "Hodnoty senzorů → ${mq?.get("prefix").str ?: "rpicore"}/…")
        Field("Server", mh, { mh = it }); Field("Port", mp, { mp = it.filter(Char::isDigit) }, number = true)
        Field("Uživatel", mu, { mu = it }); Field("Heslo", mpw, { mpw = it }, password = true)
        Button(onClick = { actions.run("mqtt", "Uloženo – restartuj modul") { g.api.setConfig("smarthome", mapOf("mqtt.enabled" to mqEn, "mqtt.host" to mh,
            "mqtt.port" to (mp.toIntOrNull() ?: 1883.also { mp = "$it" }), "mqtt.username" to mu, "mqtt.password" to mpw)) } }) { Text("Uložit") }
    }
    var rn by remember { mutableStateOf("") }; var re by remember { mutableStateOf("") }; var ro by remember { mutableStateOf(">") }
    var rv by remember { mutableStateOf("") }; var ra by remember { mutableStateOf("") }
    SectionCard("Pravidla", Icons.Default.Bolt, need = SMARTHOME) {
        val l = rules.data.orEmpty()
        if (l.isEmpty()) Empty(if (running) "Žádná pravidla" else "Modul neběží")
        l.forEach { r ->
            ListRow(raw(r["name"].str), raw("${r["entity"].str} ${r["operator"].str} ${r["value"].str} → ${r["action"].str}"), Icons.Default.Bolt) {
                SmallIconButton(Icons.Default.Delete, "Smazat", { confirm.ask("Smazat pravidlo?", raw(r["name"].str)) { actions.run("shdel", "Smazáno", onDone = { rules.reload() }) { g.api.call("smarthome", "remove_rule", r["id"].str, cls = IDEMP) } } })
            }
        }
        Divider()
        Field("Název", rn, { rn = it }); Field("Entita", re, { re = it }, placeholder = "sensor.temperature", mono = true)
        Choice("Podmínka", listOf(">", "<", ">=", "<=", "==", "!=", "contains").map { it to it }, ro) { ro = it }
        Field("Hodnota", rv, { rv = it }, placeholder = "25")
        Field("Akce", ra, { ra = it }, placeholder = "ha:light/turn_on/light.obyvak", mono = true, hint = "ha:domain/service/entity · event:název · shell:uptime")
        Text("Akce se spustí jednou, když podmínka začne platit. Znovu až potom, co platit přestane a zase začne.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { if (!running) actions.toast("Nejdřív spusť modul") else actions.run("shadd", "Pravidlo přidáno", onDone = { rules.reload(); rn = ""; re = ""; rv = ""; ra = "" }) {
            g.api.call("smarthome", "add_rule", rn, re, ro, rv, ra, cls = UNSAFE_) } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat pravidlo") }
    }
    confirm.Dialog()
}

// ---------------------------------------------------------------- Automatizace

@Composable
fun AutomationScreen() = ConfigModulePage("automation") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val gpio = cfg["gpio"].obj
    val rulesL = rememberLoad("r", enabled = running) { g.api.call("automation", "list_rules").objects() }
    val swL = rememberLoad("s", enabled = running) { g.api.call("automation", "list_switches").objects() }
    val rules = if (running) rulesL.data.orEmpty() else cfg["rules"].objects()
    val sws = if (running) swL.data.orEmpty() else cfg["pin_switches"].objects()
    val confirm = rememberConfirm()
    val sem = LocalSemantic.current
    // What isn't a number goes to the server as it is, it answers what is wrong.
    fun pins(s: String) = s.split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }.map { it.toIntOrNull() ?: it }

    var outs by remember { mutableStateOf(gpio?.get("outputs").strings().joinToString(", ")) }
    var ins by remember { mutableStateOf(gpio?.get("inputs").strings().joinToString(", ")) }
    SectionCard("GPIO piny", Icons.Default.Memory, need = listOf(Perm.CONSOLE)) {
        Field("Výstupy (BCM, čárkou)", outs, { outs = it }, placeholder = "18, 23")
        Field("Vstupy (BCM)", ins, { ins = it }, placeholder = "22")
        Note("Nepoužívej GPIO, který má krmítko (výchozí 17).", NoteKind.WARN)
        Button(onClick = { actions.run("gpio", "Uloženo – restartuj modul") { g.api.setConfig("automation", mapOf("gpio.outputs" to pins(outs), "gpio.inputs" to pins(ins))) } }) { Text("Uložit") }
    }
    var pin by remember { mutableStateOf("") }
    var readV by remember { mutableStateOf<String?>(null) }
    SectionCard("Test GPIO", Icons.Default.Bolt, need = listOf("modules:automation")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Pin", pin, { pin = it.filter(Char::isDigit); readV = null }, Modifier.width(96.dp), number = true)
            readV?.let { Text("= $it", fontWeight = FontWeight.Bold) }
        }
        Buttons {
            fun w(v: Boolean) { val p = pin.toIntOrNull() ?: run { actions.toast("Zadej pin"); return }
                confirm.ask("Nastavit GPIO $p na ${if (v) "HIGH" else "LOW"}?", "Může sepnout připojené zařízení.", danger = false) {
                    actions.run("gw", "GPIO $p → ${if (v) "HIGH" else "LOW"}", refresh = false) { g.api.call("automation", "gpio_write", p, v, cls = IDEMP) } } }
            FilledTonalButton(enabled = running, onClick = { w(true) }) { Text("HIGH") }
            OutlinedButton(enabled = running, onClick = { w(false) }) { Text("LOW") }
            OutlinedButton(enabled = running, onClick = { val p = pin.toIntOrNull() ?: run { actions.toast("Zadej pin"); return@OutlinedButton }
                actions.run("gr", refresh = false, onDone = { readV = if (it.resultText() == "1") "HIGH" else "LOW" }) { g.api.call("automation", "gpio_read", p) } }) { Text("Číst") }
        }
        if (!running) Note("Test vyžaduje běžící modul.")
    }

    // What rules can be made of; an older server doesn't have the list, there only simple rules can be typed.
    val list = remember { OpenList() }
    val offered = rememberLoad("c", enabled = running) { RuleCommands.parse(g.api.call("automation", "rule_commands")) }.data
    val commands = offered ?: remember { RuleCommands() }
    var draft by remember { mutableStateOf(RuleDraft()) }
    SectionCard("Pravidla (KDYŽ → PAK)", Icons.Default.Bolt, need = listOf("config:automation")) {
        if (rules.isEmpty()) Empty("Žádná pravidla")
        rules.forEach { r ->
            val id = r["id"].str
            ListRow(raw(r["name"].str), raw(commands.sentence(r.triggers(), r.actions(), r["match"].str == "any")) + (r["fire_count"].int?.takeIf { it > 0 }?.let { " · ${it}×" } ?: ""), Icons.Default.Bolt,
                iconTint = if (r["enabled"].bool == true) sem.ok else sem.muted, lines = 8, onClick = if (running && offered != null) ({ draft = RuleDraft(r) }) else null) {
                Switch(r["enabled"].bool == true, { en -> actions.run("rt:$id", refresh = false, onDone = { rulesL.reload() }) { g.api.call("automation", "toggle_rule", id, en, cls = IDEMP) } }, enabled = running)
                SmallIconButton(Icons.Default.Delete, "Smazat", { confirm.ask("Smazat pravidlo?", raw(r["name"].str)) {
                    actions.run("rd", "Smazáno", onDone = { rulesL.reload(); reload(); if (draft.id == id) draft = RuleDraft() }) { g.api.call("automation", "remove_rule", id, cls = IDEMP) } } })
            }
        }
        if (rules.isNotEmpty() && offered != null && LocalMay.current) Text("Klepnutím na pravidlo ho upravíš.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Divider()
        Text("Předvolby", style = MaterialTheme.typography.labelLarge)
        Buttons {
            @Composable fun preset(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, triggers: List<String>, action: String) =
                AssistChip({ draft = RuleDraft(name = tr(name), triggers = triggers, actions = listOf(action)); actions.toast("Vyplněno – zkontroluj a klikni Přidat pravidlo") }, { Text(label) }, leadingIcon = { Icon(icon, null) })
            preset("Klip při krmení", Icons.Default.Videocam, "Klip při krmení", listOf("event:fishfeeder.started"), "camera:clip:60")
            if (offered != null) preset("Klip při pohybu v noci", Icons.Default.Visibility, "Klip při pohybu v noci", listOf("event:camera.motion", "between:22:00-6:00"), "camera:clip:60")
            preset("Krmení v čas", RpIcons.Fish, "Krmení v 7:00", listOf("time:7:00"), "module:fishfeeder:feed_now")
            preset("Kamera Pryč v čas", Icons.Default.Videocam, "Kamera Pryč v 7:00", listOf("time:7:00"), "camera:away")
            preset("Kamera Doma v čas", Icons.Default.Home, "Kamera Doma v 7:15", listOf("time:7:15"), "camera:home")
        }
        Divider()
        RuleForm(draft, commands, list, running, { draft = RuleDraft() }) { triggers, does ->
            val d = draft
            actions.run("ra", if (d.id == null) "Pravidlo přidáno" else "Pravidlo uloženo", onDone = { rulesL.reload(); draft = RuleDraft() }) {
                if (d.id != null) g.api.call("automation", "update_rule", d.id, d.name, triggers, does, d.match, cls = IDEMP)
                else if (offered != null) g.api.call("automation", "add_rule", d.name, triggers, does, d.match, cls = UNSAFE_)
                else g.api.call("automation", "add_rule", d.name, triggers.firstOrNull().orEmpty(), does.firstOrNull().orEmpty(), cls = UNSAFE_)
            }
        }
        if (LocalMay.current && !may(Perm.CONSOLE)) Note("Pravidlo smí spouštět jen to, na co máš oprávnění.")
    }

    var sn by remember { mutableStateOf("") }; var sp by remember { mutableStateOf("") }; var pull by remember { mutableStateOf("up") }; var ht by remember { mutableStateOf("1000") }
    var presses by remember { mutableStateOf(List(4) { CommandState() }) }
    SectionCard("Fyzická tlačítka", Icons.Default.GridView, need = listOf(Perm.CONSOLE)) {
        if (sws.isEmpty()) Empty("Žádná tlačítka")
        sws.forEach { s ->
            val id = s["id"].str
            fun act(k: String) = s[k].str?.ifBlank { null }?.let { raw(commands.say(RuleCommands.Kind.ACTION, it) ?: it) } ?: "—"
            ListRow("${raw(s["name"].str)} · GPIO ${s["pin"].str}",
                "1×: ${act("on_single")} · 2×: ${act("on_double")} · 3×: ${act("on_triple")} · držet: ${act("on_hold")}", Icons.Default.RadioButtonChecked, lines = 8) {
                Switch(s["enabled"].bool == true, { en -> actions.run("st:$id", refresh = false, onDone = { swL.reload() }) { g.api.call("automation", "toggle_switch", id, en, cls = IDEMP) } }, enabled = running)
                SmallIconButton(Icons.Default.Delete, "Smazat", { confirm.ask("Smazat tlačítko?", raw(s["name"].str)) { actions.run("sd", "Smazáno", onDone = { swL.reload(); reload() }) { g.api.call("automation", "remove_switch", id, cls = IDEMP) } } })
            }
        }
        Divider()
        Field("Název", sn, { sn = it }, placeholder = "Tlačítko u dveří"); Field("GPIO (BCM)", sp, { sp = it.filter(Char::isDigit) }, number = true)
        Choice("Zapojení", listOf("up" to "Pull-up (tlačítko na GND)", "down" to "Pull-down (na 3,3 V)"), pull) { pull = it }
        Field("Podržení (ms)", ht, { ht = it.filter(Char::isDigit) }, number = true)
        listOf("1× stisk", "2× stisk", "3× stisk", "Podržení").forEachIndexed { n, label -> CommandField(label, RuleCommands.Kind.ACTION, commands, presses[n], list, "camera:toggle") }
        Button(enabled = running, onClick = {
            val p = sp.toIntOrNull()
            if (sn.isBlank() || p == null) { actions.toast("Vyplň název a pin"); return@Button }
            actions.run("sa", "Tlačítko přidáno", onDone = { swL.reload(); sn = ""; sp = ""; presses = List(4) { CommandState() } }) { g.api.call("automation", "add_switch", sn, p, *presses.map { it.command }.toTypedArray(), pull, ht.toIntOrNull() ?: 1000, cls = UNSAFE_) }
        }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat tlačítko") }
    }
    confirm.Dialog()
}
