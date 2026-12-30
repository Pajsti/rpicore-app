package cz.rpicore.app.ui.screens

import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.rememberActions
import cz.rpicore.app.ui.rememberAppScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.data.EndpointMode
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.AuthState
import cz.rpicore.app.core.net.CleartextPolicy
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.core.net.HttpProber
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.userMessage
import cz.rpicore.app.ui.LocalGraph
import cz.rpicore.app.ui.LocalSnackbar
import cz.rpicore.app.ui.components.Badge
import cz.rpicore.app.ui.components.Buttons
import cz.rpicore.app.ui.components.Field
import cz.rpicore.app.ui.components.KeyValue
import cz.rpicore.app.ui.components.Note
import cz.rpicore.app.ui.components.NoteKind
import cz.rpicore.app.ui.components.SectionCard
import cz.rpicore.app.ui.components.ToggleRow
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.launch

/** První spuštění: adresy serveru a heslo (IMPLEMENTATION_PLAN E3). */
@Composable
fun OnboardingScreen() {
    val snack = LocalSnackbar.current
    androidx.compose.material3.Scaffold(snackbarHost = { cz.rpicore.app.ui.i18n.TrSnackbarHost(snack) }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("RPIcore", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("Připojení k domácímu serveru. Zadej lokální adresu (doma) a adresu přes Tailscale (venku) – appka mezi nimi přepíná sama.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ServerForm(onboarding = true)
            }
        }
    }
}

@Composable
fun ServersScreen() {
    val g = LocalGraph.current
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val auth by g.client.auth.collectAsStateWithLifecycle()
    val status by g.server.status.collectAsStateWithLifecycle()
    val sem = LocalSemantic.current
    val scope = rememberCoroutineScope()

    SectionCard("Aktivní připojení", Icons.Default.VpnLock) {
        for (id in EndpointId.entries - EndpointId.PHONE) {      // only the watch connects through the phone
            val h = ep.health(id)
            val cfg = ep.configs[id]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(id.label, Modifier.width(90.dp), fontWeight = if (ep.active == id) FontWeight.Bold else null)
                Text(cfg?.base?.toString()?.let { raw(it) } ?: "nenastaveno", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                when {
                    cfg?.usable != true -> Badge("vypnuto", sem.muted)
                    h.reachable -> Badge((if (ep.active == id) "aktivní · " else "") + (h.latencyMs?.let { "$it ms" } ?: "OK"), sem.ok)
                    else -> Badge(h.skipped ?: h.lastError ?: "nedostupný", if (h.skipped != null) sem.muted else sem.err)
                }
            }
        }
        Text("Režim", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(EndpointMode.AUTO to "Automaticky", EndpointMode.FORCE_LOCAL to "Jen lokální", EndpointMode.FORCE_TAILSCALE to "Jen Tailscale").forEach { (m, l) ->
                FilterChip(st.endpointMode == m, { scope.launch { g.settings.update { it.copy(endpointMode = m) } } }, { Text(l) })
            }
        }
        Text("Automaticky: doma lokální adresa, mimo Wi-Fi Tailscale; po návratu domů zpět na lokální (≥ 10 s stability).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        status?.let { s ->
            KeyValue("Server", raw(s.host.hostname))
            KeyValue("Tvoje IP", s.clientIp, mono = true)
            s.role?.let { KeyValue("Role", it.label) }
            KeyValue("Oprávnění", if (s.perms.containsAll(Perm.ALL)) "všechna" else rightsText(s.perms).ifEmpty { "žádná – nastavíš je v Přístupu" })
        }
        KeyValue("Přihlášení", when (auth) {
            AuthState.Ok -> "OK"; AuthState.NeedPassword -> "chybí heslo"; AuthState.InvalidPassword -> "heslo odmítnuto"
            is AuthState.Locked -> "dočasně zablokováno"; AuthState.Unknown -> if (status != null) "není potřeba / OK" else "—"
        })
    }
    ServerForm(onboarding = false)
    ServicesCard()
}

/** Adresy dalších webových služeb v domácí síti (WLED, Pi-hole). Prázdné Pi-hole = odvodit z adresy serveru.
 *  The WLED address belongs to the server (start page, panel, all phones); who may not change it there has it only here. */
@Composable
private fun ServicesCard() {
    val g = LocalGraph.current
    val actions = rememberActions()
    val scope = rememberAppScope()
    val st = g.settings.current
    val s by g.server.status.collectAsStateWithLifecycle()
    var wled by rememberSaveable { mutableStateOf(st.wled) }
    val canServer = s?.wledUrl != null && s?.can(Perm.ADMIN) == true
    var onServer by rememberSaveable { mutableStateOf(st.wledUrl.isBlank()) }
    var phL by rememberSaveable { mutableStateOf(st.piholeLocalUrl) }
    var phT by rememberSaveable { mutableStateOf(st.piholeTailscaleUrl) }
    SectionCard("Další služby", Icons.Default.Lightbulb) {
        Field("WLED LED pásek", wled, { wled = it }, placeholder = "http://192.168.1.60", uri = true,
            hint = if (st.wledServerUrl.isNotBlank() && !(canServer && onServer)) "Prázdné = adresa ze serveru" else "Prázdné = bez LED pásku")
        if (canServer) ToggleRow("Uložit na server", onServer, { onServer = it }, "Platí pak i pro rozcestník a ostatní telefony")
        Field("Pi-hole doma", phL, { phL = it }, placeholder = "automaticky http://<server>/admin/", uri = true)
        Field("Pi-hole přes Tailscale", phT, { phT = it }, placeholder = "automaticky", uri = true)
        Buttons {
            Button(onClick = {
                scope.launch {
                    fun full(u: String) = u.trim().let { if (it.isEmpty() || "://" in it) it else "http://$it" }
                    wled = full(wled); phL = full(phL); phT = full(phT)
                    val bad = listOf(wled, phL, phT).filter { it.isNotEmpty() }.firstNotNullOfOrNull { CleartextPolicy.validateBase(it).exceptionOrNull() }
                    val failed = bad?.message ?: if (canServer && onServer && wled != s?.wledUrl) runCatching { g.api.setConfig("webui", mapOf("wled_url" to wled)) }
                        .exceptionOrNull()?.userMessage() else null
                    if (failed == null) {
                        g.settings.update {
                            val set = it.copy(wledUrl = wled, piholeLocalUrl = phL, piholeTailscaleUrl = phT)
                            if (canServer && onServer) set.withServerWled(wled.trimEnd('/')) else set
                        }
                        wled = g.settings.current.wled
                        g.server.refreshSoon()
                    }
                    actions.toast(failed ?: "Uloženo")
                }
            }) { Text("Uložit") }
        }
    }
}

@Composable
private fun ServerForm(onboarding: Boolean) {
    val g = LocalGraph.current
    val actions = rememberActions()
    val scope = rememberAppScope()
    val st = g.settings.current
    var local by rememberSaveable { mutableStateOf(st.localUrl) }
    var ts by rememberSaveable { mutableStateOf(st.tailscaleUrl) }
    var localEn by rememberSaveable { mutableStateOf(st.localEnabled) }
    var tsEn by rememberSaveable { mutableStateOf(st.tailscaleEnabled) }
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    val hasPw = g.credentials.password != null

    SectionCard("Adresy serveru", Icons.Default.Home) {
        Field("Lokální adresa (doma)", local, { local = it }, placeholder = "http://192.168.1.x:8888", uri = true,
            hint = "IP adresa nebo hostname Raspberry Pi v domácí síti, port 8888")
        ToggleRow("Používat lokální adresu", localEn, { localEn = it })
        Field("Tailscale adresa (venku)", ts, { ts = it }, placeholder = "http://rpicore-tail:8888", uri = true,
            hint = "MagicDNS jméno nebo 100.x.y.z (šifrováno tunelem), případně https://…ts.net")
        ToggleRow("Používat Tailscale", tsEn, { tsEn = it })
        results.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(enabled = !busy, onClick = {
            scope.launch {
                busy = true
                val prober = HttpProber(g.client.http)
                results = listOf(EndpointId.LOCAL to local, EndpointId.TAILSCALE to ts).filter { it.second.isNotBlank() }.map { (id, u) ->
                    val base = CleartextPolicy.validateBase(u, CleartextPolicy.RPICORE_PORT).getOrElse { return@map "${id.label}: ${it.message}" }
                    val r = prober.probe(id, base)
                    "${id.label}: " + if (r.ok) "✓ rpicore odpovídá (${r.latencyMs} ms)" else "✗ ${r.error}"
                }
                busy = false
            }
        }) { Text("Otestovat spojení") }
    }

    SectionCard("Heslo RPIcore", Icons.Default.Lock) {
        Field("Heslo", pw, { pw = it }, password = true, hint = if (hasPw) "Uložené heslo zůstane, pokud pole necháš prázdné." else
            "Pokud má telefon na serveru roli Admin (Přístup → IP), heslo není potřeba.")
        Note("Heslo se ukládá šifrovaně (Android Keystore) a nikdy se neposílá na adresu, kde neběží rpicore.", NoteKind.INFO)
    }

    Buttons {
        Button(enabled = !busy, onClick = {
            scope.launch {
                busy = true
                try {
                    val lv = local.takeIf { it.isNotBlank() }?.let { CleartextPolicy.validateBase(it, CleartextPolicy.RPICORE_PORT).getOrThrow().toString().trimEnd('/') } ?: ""
                    val tv = ts.takeIf { it.isNotBlank() }?.let { CleartextPolicy.validateBase(it, CleartextPolicy.RPICORE_PORT).getOrThrow().toString().trimEnd('/') } ?: ""
                    if (lv.isEmpty() && tv.isEmpty()) throw IllegalArgumentException("Zadej aspoň jednu adresu")
                    local = lv; ts = tv
                    g.settings.update { it.copy(localUrl = lv, tailscaleUrl = tv, localEnabled = localEn, tailscaleEnabled = tsEn) }
                    g.endpoints.applySettings(g.settings.current)
                    g.endpoints.awaitActive(8_000) ?: throw RpiError.Unreachable("Ani jedna adresa neodpovídá jako rpicore")
                    g.client.invalidPasswordAcknowledged()
                    if (pw.isNotBlank()) g.client.login(pw)
                    val s = g.server.refresh() ?: run {
                        val c = g.server.conn.value
                        throw if (c is cz.rpicore.app.core.data.ConnState.Offline && c.auth) RpiError.Unauthorized()
                        else IllegalStateException((c as? cz.rpicore.app.core.data.ConnState.Offline)?.message ?: "Server neodpověděl")
                    }
                    g.settings.update { it.copy(onboarded = true, serverFingerprint = s.host.hostname) }
                    pw = ""
                    actions.toast("Připojeno k ${raw(s.host.hostname)}")
                } catch (e: Exception) {
                    actions.toast(when (e) {
                        is RpiError.Unauthorized -> "Server vyžaduje heslo"
                        is IllegalStateException -> e.message ?: "Chyba"
                        else -> e.userMessage()
                    })
                } finally { busy = false }
            }
        }) {
            if (busy) { CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
            Text(if (onboarding) "Připojit" else "Uložit a připojit")
        }
        if (!onboarding && hasPw) TextButton(onClick = {
            scope.launch { g.client.logout(); g.server.clear(); actions.toast("Odhlášeno, heslo smazáno") }
        }) { Text("Odhlásit a smazat heslo") }
    }
}
