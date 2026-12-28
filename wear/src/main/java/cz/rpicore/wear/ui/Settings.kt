package cz.rpicore.wear.ui

import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.SwitchButton
import cz.rpicore.wear.ui.i18n.Text
import androidx.wear.input.RemoteInputIntentHelper
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.data.EndpointMode
import cz.rpicore.app.core.net.AuthState
import cz.rpicore.app.core.net.CleartextPolicy
import cz.rpicore.app.core.net.EndpointId
import kotlinx.coroutines.launch

private const val KEY = "text"

@Composable
fun SettingsScreen() {
    val g = LocalGraph.current
    val actions = rememberActions()
    val scope = rememberCoroutineScope()
    val set by g.settings.flow.collectAsStateWithLifecycle()
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val auth by g.client.auth.collectAsStateWithLifecycle()
    var target by remember { mutableStateOf<String?>(null) }
    var askLogout by remember { mutableStateOf(false) }

    val input = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.let { RemoteInput.getResultsFromIntent(it) }?.getCharSequence(KEY)?.toString()?.trim()
        val t = target; target = null
        if (text.isNullOrEmpty() || t == null) return@rememberLauncherForActivityResult
        when (t) {
            "pw" -> actions.run("pw", "Přihlášeno", onDone = { g.server.refreshSoon() }) { g.client.login(text) }
            else -> {
                val v = CleartextPolicy.validateBase(text, if (t == "wled") null else CleartextPolicy.RPICORE_PORT)
                if (v.isFailure) actions.fail(v.exceptionOrNull()?.message ?: "Neplatná adresa")
                else scope.launch {
                    val url = v.getOrThrow().toString().trimEnd('/')
                    g.settings.update { when (t) { "local" -> it.copy(localUrl = url); "ts" -> it.copy(tailscaleUrl = url); else -> it.copy(wledUrl = url) } }
                }
            }
        }
    }
    fun ask(t: String, label: String) {
        target = t
        val i = RemoteInputIntentHelper.createActionRemoteInputIntent()
        RemoteInputIntentHelper.putRemoteInputsExtra(i, listOf(RemoteInput.Builder(KEY).setLabel(label).build()))
        input.launch(i)
    }

    fun health(id: EndpointId): String {
        val h = ep.health(id)
        return when {
            ep.configs[id]?.usable != true -> "nenastaveno"
            h.reachable -> (if (ep.active == id) "aktivní" else "dostupné") + (h.latencyMs?.let { " · $it ms" } ?: "")
            else -> h.skipped ?: h.lastError ?: "zkouším…"
        }
    }

    ListScreen {
        item { Header("Nastavení") }
        item {
            ActionButton("Převzít z telefonu", Icons.Default.SyncAlt, enabled = !actions.isBusy("sync"), primary = !ep.anyConfigured,
                secondary = "Adresy, WLED a heslo") {
                actions.run("sync", "Převzato") { g.syncFromPhone()?.let { throw IllegalStateException(it) } }
            }
        }
        item { ActionButton("Lokální adresa", Icons.Default.Router, secondary = health(EndpointId.LOCAL) + "\n" + raw(set.localUrl.substringAfter("://"))) { ask("local", "Lokální adresa (http://192.168.…:8888)") } }
        item { ActionButton("Tailscale", Icons.Default.Cloud, secondary = health(EndpointId.TAILSCALE) + "\n" + raw(set.tailscaleUrl.substringAfter("://"))) { ask("ts", "Adresa Tailscale") } }
        item { ActionButton("Přes telefon", Icons.Default.Smartphone, secondary = health(EndpointId.PHONE)) { g.endpoints.recheckNow() } }
        item {
            SwitchButton(checked = set.endpointMode == EndpointMode.AUTO, modifier = Modifier.fillMaxWidth(),
                onCheckedChange = { on -> scope.launch { g.settings.update { it.copy(endpointMode = if (on) EndpointMode.AUTO else EndpointMode.FORCE_LOCAL) } } },
                label = { Text("Automatická cesta") },
                secondaryLabel = { Text(if (set.endpointMode == EndpointMode.AUTO) "lokální › Tailscale › telefon" else "jen lokální adresa") })
        }
        item {
            val st = when (auth) {
                AuthState.Ok -> "přihlášeno"
                AuthState.InvalidPassword -> "server heslo odmítl"
                AuthState.NeedPassword -> "chybí heslo"
                is AuthState.Locked -> "dočasně zablokováno"
                AuthState.Unknown -> if (g.credentials.password != null) "heslo uloženo" else "bez hesla"
            }
            ActionButton("Heslo", Icons.Default.Key, secondary = st) { ask("pw", "Heslo k RPIcore") }
        }
        item { ActionButton("WLED", Icons.Default.Lightbulb, secondary = raw(set.wledUrl)) { ask("wled", "Adresa WLED") } }
        item {
            val cur = when (set.language) { "cs" -> "Čeština"; "en" -> "English"; else -> "Podle systému" }
            ActionButton("Jazyk / Language", Icons.Default.Language, secondary = cur) {
                val next = when (set.language) { "system" -> "cs"; "cs" -> "en"; else -> "system" }
                scope.launch { g.settings.update { it.copy(language = next) } }
            }
        }
        item { ActionButton("Zkontrolovat spojení", Icons.Default.Refresh) { g.endpoints.recheckNow(); g.server.refreshSoon() } }
        item { ActionButton("Odhlásit", Icons.AutoMirrored.Filled.Logout) { askLogout = true } }
        item { Note("Bez telefonu jdou hodinky přímo přes Wi-Fi/LTE. Doma s telefonem přes Bluetooth používají telefon.") }
    }
    ConfirmDialog(askLogout, "Odhlásit hodinky?", "Smaže uložené heslo z hodinek.", onDismiss = { askLogout = false }) {
        actions.run("logout", "Odhlášeno") { g.client.logout(); g.credentials.clearAll() }
    }
}
