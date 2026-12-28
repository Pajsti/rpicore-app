package cz.rpicore.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.SwitchButton
import cz.rpicore.wear.ui.i18n.Text
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.double
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.objects
import cz.rpicore.app.core.json.str
import cz.rpicore.app.core.net.RequestClass
import kotlinx.coroutines.delay

private class Switch(val key: String, val title: String, val desc: String)

private val MYTAIL = listOf(
    Switch("funnel", "Funnel", "Veřejně na internetu"),
    Switch("lan", "LAN access", "Domácí síť přes tailnet"),
    Switch("exit", "Exit node", "RPi jako výstup do internetu"),
)

/** Stejná varování jako v telefonu: akce, která něco zveřejní nebo někoho odřízne. */
private fun mytailWarning(key: String, on: Boolean): String? = when {
    key == "funnel" && on -> "Funnel zveřejní Pi-hole a panel RPIcore na internetu."
    key == "lan" && !on -> "Kdo jde do domácí sítě přes Tailscale (např. WLED), ztratí přístup."
    key == "exit" && !on -> "Zařízení, která chodí na internet přes RPi, přijdou o spojení."
    else -> null
}

/** Síť: přepínače Tailscale (mytail), Wake-on-LAN uložených zařízení, Pi-hole (když běží modul network). */
@Composable
fun NetworkScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    val tail = rememberLoad("mytail") { g.api.system("mytail") }
    val wol = rememberLoad("wol") { g.api.wolDevices()["devices"].objects() }
    val phOn = s?.running("network") == true
    val ph = rememberLoad("ph", phOn) { if (phOn) g.api.call("network", "pihole_status") else null }
    var ask by remember { mutableStateOf<Pair<Switch, Boolean>?>(null) }

    fun setTail(sw: Switch, on: Boolean) = actions.run("mytail", sw.title + if (on) " zapnut" else " vypnut", onDone = { tail.reload() }) {
        g.api.system("mytail_set", sw.key, on)
    }

    ListScreen {
        item { Header("Síť") }
        item { Header("Tailscale") }
        when {
            tail.data == null && tail.error != null -> item { ErrorBox(tail.error) { tail.reload() } }
            tail.data == null -> item { Spinner() }
            else -> MYTAIL.forEach { sw ->
                item {
                    val on = tail.data[sw.key].bool == true
                    SwitchButton(checked = on, enabled = !actions.isBusy("mytail") && !tail.loading, modifier = Modifier.fillMaxWidth(),
                        onCheckedChange = { v -> if (mytailWarning(sw.key, v) != null) ask = sw to v else setTail(sw, v) },
                        label = { Text(sw.title) }, secondaryLabel = { Text(if (actions.isBusy("mytail")) "měním…" else sw.desc) })
                }
            }
        }

        item { Header("Probudit (WoL)") }
        when {
            wol.data == null && wol.error != null -> item { ErrorBox(wol.error) { wol.reload() } }
            wol.data == null -> item { Spinner() }
            wol.data.isEmpty() -> item { Note("Žádná uložená zařízení – přidej je v telefonu (Síť › Wake-on-LAN).") }
            else -> wol.data.forEach { d ->
                val mac = d["mac"].str.orEmpty()
                item {
                    ActionButton(raw(d["name"].str).ifBlank { "Bez názvu" }, Icons.Default.Computer, enabled = !actions.isBusy("wol:$mac"), secondary = raw(mac)) {
                        actions.run("wol:$mac", "Probouzím") { g.api.wolWake(mac, d["broadcast"].str ?: "255.255.255.255") }
                    }
                }
            }
        }

        if (phOn) {
            item { Header("Pi-hole") }
            ph.data?.let { p ->
                val st = p["stats"]
                item { InfoRow("Zablokováno", "${fmt1(st["ads_percent"].double ?: 0.0)} %") }
                item { InfoRow("FTL", if (p["ftl_active"].bool == true) "běží" else "stojí") }
            } ?: item { if (ph.error != null) ErrorBox(ph.error) { ph.reload() } else Spinner() }
            item {
                ActionButton("Pauza 5 min", Icons.Default.Pause, enabled = !actions.isBusy("ph")) {
                    actions.run("ph", "Pi-hole pozastaven", onDone = { delay(1500); ph.reload() }) {
                        g.api.call("network", "pihole_disable", 300, cls = RequestClass.IDEMPOTENT_WRITE)
                    }
                }
            }
            item {
                ActionButton("Zapnout blokování", Icons.Default.Shield, enabled = !actions.isBusy("ph")) {
                    actions.run("ph", "Pi-hole zapnut", onDone = { delay(1500); ph.reload() }) {
                        g.api.call("network", "pihole_enable", cls = RequestClass.IDEMPOTENT_WRITE)
                    }
                }
            }
        }
    }
    val a = ask
    ConfirmDialog(a != null, a?.let { (if (it.second) "Zapnout " else "Vypnout ") + it.first.title + "?" }.orEmpty(),
        a?.let { mytailWarning(it.first.key, it.second) }, onDismiss = { ask = null }) {
        if (a != null) setTail(a.first, a.second)
    }
}
