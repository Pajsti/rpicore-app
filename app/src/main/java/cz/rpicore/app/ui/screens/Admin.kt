package cz.rpicore.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import cz.rpicore.app.ui.i18n.Icon
import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// ---------------------------------------------------------------- Více

@Composable
fun MoreScreen() {
    StatusLease(10_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val bottom = setOf("overview", "feeder", "camera", "media")
    for (sec in Pages.sections) {
        val pages = Pages.all.filter { it.section == sec && it.route !in bottom && Pages.visible(it, s) && Pages.exists(it, s, g.settings.current) }
        if (pages.isEmpty()) continue
        SectionCard(sec) {
            pages.forEach { p ->
                val st = p.module?.let { s?.module(it)?.status }
                ListRow(p.title, p.desc, p.icon, iconTint = st?.let { statusColor(it) } ?: MaterialTheme.colorScheme.primary, onClick = { nav(p.route) }) {
                    if (st != null && st != cz.rpicore.app.core.model.ModStatus.NOT_LOADED) StatusBadge(st)
                }
            }
        }
    }
    // Moduly serveru, které appka nezná – generická stránka
    val known = Pages.all.mapNotNull { it.module }.toSet() + "tailscale"
    val extra = s?.let { st -> ((st.available + st.modules.keys).toSet() - known).filter { st.can(lookNeeds(it)) } }.orEmpty().sorted()
    if (extra.isNotEmpty()) SectionCard("Další moduly") {
        extra.forEach { n -> ListRow(Pages.moduleTitle(n), Pages.moduleDesc(n, s), Pages.moduleIcon(n), onClick = { nav("module/$n") }) { s?.module(n)?.status?.let { StatusBadge(it) } } }
    }
}

// ---------------------------------------------------------------- Pi-hole (WebView)

/** Adresa Pi-hole admin pro aktivní endpoint: nastavená ručně, jinak `http://<host rpicore>/admin/`. */
fun piholeUrl(g: cz.rpicore.app.AppGraph): String? {
    val ep = g.endpoints.state.value
    val st = g.settings.current
    val custom = when (ep.active) { EndpointId.LOCAL -> st.piholeLocalUrl; EndpointId.TAILSCALE -> st.piholeTailscaleUrl; EndpointId.PHONE, null -> "" }
    if (custom.isNotBlank()) return custom
    val base = ep.activeBase ?: return null
    return base.newBuilder().port(80).encodedPath("/admin/").build().toString()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PiholeScreen() {
    val g = LocalGraph.current
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val url = remember(ep.active) { piholeUrl(g) }
    if (url == null) { Column(Modifier.padding(12.dp)) { ConnectionBanner(); Empty("Server není dostupný.") }; return }
    WebPage(url, "Pi-hole nejde načíst", "Adresu můžeš změnit v Nastavení → Servery → Další služby.")
}

/** WLED LED pásek: jeho vlastní web UI. Běží jen v domácí síti (přes Tailscale jen s routováním podsítě). */
@Composable
fun WledScreen() {
    val g = LocalGraph.current
    val st by g.settings.flow.collectAsStateWithLifecycle(g.settings.current)
    val url = st.wled.trim().ifBlank { null }
    if (url == null) { Column(Modifier.padding(12.dp)) { Empty("Adresa WLED není nastavená (Nastavení → Servery → Další služby).") }; return }
    WebPage(if ("://" in url) url else "http://$url", "WLED nejde načíst",
        "Pásek je dostupný jen v domácí Wi-Fi. Adresu změníš v Nastavení → Servery → Další služby.")
}

/** Vestavěný prohlížeč pro webová UI služeb (Pi-hole, WLED): zpět v historii, odkazy mimo host do prohlížeče. */
@Composable
fun WebPage(url: String, errorTitle: String, errorHint: String) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var canBack by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var shown by remember(url) { mutableStateOf(false) }        // until the first page comes the view draws only black
    BackHandler(canBack) { web?.goBack() }
    val host = remember(url) { android.net.Uri.parse(url).host }
    val refreshes = LocalRefresh.current
    val before = remember { refreshes }
    LaunchedEffect(refreshes) { if (refreshes != before) { error = null; web?.reload() } }
    Column(Modifier.fillMaxSize()) {
        // Telefon na šířku: místo patří stránce, znovu ji načte „Obnovit“ v horní liště.
        if (LocalConfiguration.current.screenHeightDp >= 480) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(raw(url), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            SmallIconButton(Icons.Default.Refresh, "Načíst znovu", { error = null; web?.reload() })
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Note("$errorTitle: $it. $errorHint", NoteKind.ERR, Modifier.padding(12.dp)) }
        key(url) {
            AndroidView(factory = { ctx ->
                WebView(ctx).apply {
                    // Jinak si WebView bere výšku podle obsahu a pro stránku, která se řídí výškou okna, je okno vysoké 0.
                    layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    CookieManager.getInstance().setAcceptCookie(true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageCommitVisible(view: WebView, u: String?) { shown = true }
                        override fun onPageFinished(view: WebView, u: String?) { loading = false; shown = true; canBack = view.canGoBack() }
                        override fun onPageStarted(view: WebView, u: String?, favicon: android.graphics.Bitmap?) { loading = true; error = null }
                        override fun onReceivedError(view: WebView, req: android.webkit.WebResourceRequest, err: android.webkit.WebResourceError) {
                            if (!req.isForMainFrame) return
                            error = when (err.errorCode) {
                                ERROR_CONNECT -> "zařízení neodpovídá"
                                ERROR_TIMEOUT -> "zařízení neodpovědělo včas"
                                ERROR_HOST_LOOKUP -> "adresu se nepodařilo najít"
                                else -> raw(err.description?.toString())
                            }
                            loading = false
                        }
                        // Without this the page would only stay empty.
                        @SuppressLint("WebViewClientOnReceivedSslError")
                        override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, e: android.net.http.SslError) {
                            handler.cancel(); error = "certifikát té adresy není důvěryhodný"; loading = false
                        }
                        // Mimo host služby (dokumentace apod.) otevřít v prohlížeči.
                        override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest): Boolean {
                            if (req.url.host == host) return false
                            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, req.url)) }
                            return true
                        }
                    }
                    loadUrl(url)
                    web = this
                }
            // The browser's own error page would only repeat the message above.
            }, modifier = (if (error == null) Modifier.fillMaxSize() else Modifier.size(0.dp)).clipToBounds().alpha(if (shown && error == null) 1f else 0f), onRelease = { it.destroy(); web = null })
        }
    }
}

// ---------------------------------------------------------------- Systém

@Composable
fun SystemScreen() {
    StatusLease(10_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    val confirm = rememberConfirm()
    val st = s ?: run { Loading(); return }
    var out by remember { mutableStateOf<Pair<String, String>?>(null) }
    SectionCard("Informace", Icons.Default.Dns) {
        KeyValue("Hostname", raw(st.host.hostname.ifBlank { "—" })); KeyValue("IP", st.host.ip.ifBlank { "—" }, mono = true)
        KeyValue("Běží", dur(st.host.uptimeS)); KeyValue("Čas RPi", fmtDate(st.host.time))
        KeyValue("Teplota", fmt(st.stats.cpuTemp?.takeIf { it > 0 }, 1, " °C")); KeyValue("RAM", "${st.stats.ramUsedMb?.toInt() ?: 0} / ${st.stats.ramTotalMb?.toInt() ?: 0} MB")
        KeyValue("Tvoje IP", st.clientIp, mono = true)
        if (st.can(Perm.CONSOLE)) OutlinedButton(onClick = { actions.run("info", refresh = false, onDone = { r -> out = "Systém" to ((r as? JsonObject)?.get("stdout").str ?: r.resultText()) }) {
            g.api.shell("uptime; echo; df -h / /mnt/* 2>/dev/null; echo; free -h; echo; vcgencmd get_throttled 2>/dev/null; cat /proc/device-tree/model 2>/dev/null; echo; uname -a") } }) {
            Icon(Icons.Default.Search, null); cz.rpicore.app.ui.components.Gap(); Text("Podrobnosti") }
    }
    if (st.can(Perm.SYSTEM)) SectionCard("Ovládání", Icons.Default.PowerSettingsNew) {
        ListRow("Restart RPIcore", "Restartuje službu – appka se po chvíli sama připojí", Icons.Default.RestartAlt, onClick = {
            confirm.ask("Restartovat RPIcore?", "Všechny moduly se na chvíli zastaví (krmení, nahrávání, hudba).") { actions.run("srv", "Restartuji…") { g.api.server("restart") } } })
        ListRow("Zastavit RPIcore", "systemd ho do 10 s znovu spustí", Icons.Default.Stop, iconTint = MaterialTheme.colorScheme.error, onClick = {
            confirm.ask("Zastavit RPIcore?") { actions.run("srv", "Zastavuji…") { g.api.server("shutdown") } } })
        ListRow("Restart RPi", "systemctl reboot", Icons.Default.RestartAlt, onClick = {
            confirm.ask("Restartovat Raspberry Pi?", "RPi bude asi minutu nedostupné.") { actions.run("pi", "RPi se restartuje…") { g.api.system("reboot") } } })
        ListRow("Vypnout RPi", "systemctl poweroff – zapnout půjde jen fyzicky", Icons.Default.PowerSettingsNew, iconTint = MaterialTheme.colorScheme.error, onClick = {
            confirm.ask("Vypnout Raspberry Pi?", "Zapnout ho půjde jen fyzicky (odpojením napájení).") { actions.run("pi", "RPi se vypíná…") { g.api.system("poweroff") } } })
    }
    if (st.can(Perm.ADMIN)) PasswordCard(actions)
    if (st.can(Perm.SYSTEM)) FanCard(actions)
    if (st.can(Perm.SYSTEM)) UsbCard(actions, confirm) { out = it }
    if (st.can(Perm.SYSTEM)) MytailCard(actions, confirm) { out = it }
    confirm.Dialog()
    out?.let { (t, x) -> OutputDialog(t, raw(x), { out = null }) }
}

@Composable
private fun PasswordCard(actions: Actions) {
    val g = LocalGraph.current
    var old by remember { mutableStateOf("") }; var n1 by remember { mutableStateOf("") }; var n2 by remember { mutableStateOf("") }
    var which by remember { mutableStateOf("rpicore") }
    val cfg = rememberLoad("webui-cfg") { g.api.config("webui").obj }
    // An older server doesn't know the second password and would change the main one instead.
    val hasGate = cfg.data?.get("gateway").bool == true && cfg.data?.containsKey("gateway_password_hash") == true
    val gate = hasGate && which == "gateway"
    val own = !cfg.data?.get("gateway_password_hash").str.isNullOrEmpty()
    fun change(new: String) {
        actions.run("pw", "Heslo změněno", refresh = false, onDone = {
            if (gate) cfg.reload() else if (g.credentials.password != null) g.credentials.password = new
            old = ""; n1 = ""; n2 = "" }) { g.api.changePassword(old, new, if (gate) "gateway" else "rpicore") }
    }
    SectionCard("Zabezpečení", Icons.Default.Lock) {
        if (hasGate) Choice("Které heslo", listOf("rpicore" to "RPIcore", "gateway" to "Vstup z internetu"), which) { which = it }
        if (gate) {
            Note("Otevírá rozcestník, Pi-hole a WLED z internetu.")
            Note(if (own) "Teď má vlastní heslo." else "Teď je stejné jako heslo RPIcore.")
        }
        Field(if (hasGate) "Současné heslo RPIcore" else "Současné heslo", old, { old = it }, password = true)
        Field("Nové heslo", n1, { n1 = it }, password = true, hint = "Aspoň 10 znaků")
        Field("Nové heslo znovu", n2, { n2 = it }, password = true)
        Buttons {
            Button(enabled = !actions.isBusy("pw"), onClick = {
                when {
                    n1.length < 10 -> actions.toast("Nové heslo musí mít aspoň 10 znaků")
                    n1 != n2 -> actions.toast("Hesla se neshodují")
                    else -> change(n1)
                }
            }) { Text("Změnit heslo") }
            if (gate && own) OutlinedButton(enabled = !actions.isBusy("pw"), onClick = { change("") }) { Text("Stejné jako RPIcore") }
            else OutlinedButton(onClick = { actions.run("portal", refresh = false, onDone = { r -> actions.toast((r as? JsonObject)?.get("path").str?.let { "Portál zapsán: ${raw(it)}" } ?: "Hotovo") }) { g.api.portalUpdate() } }) {
                Text("Vytvořit rozcestník znovu") }
        }
    }
}

@Composable
private fun FanCard(actions: Actions) {
    val g = LocalGraph.current
    val fan = rememberLoad("fan") { g.api.system("fan") }
    val ok = fan.data != null
    SectionCard("Ventilátor (rpifan)", Icons.Default.Air) {
        Note("Volá jen „rpifan on/off“. Nad 50 °C se rpifan sám vrátí do automatiky.")
        ToggleRow("Ventilátor", fan.data?.get("on").bool == true, { on ->
            actions.run("fan", "Ventilátor " + if (on) "zapnut" else "vypnut", refresh = false, onDone = { fan.reload() }) { g.api.system(if (on) "fan_on" else "fan_off") }
        }, subtitle = if (ok) raw(fan.data["text"].str?.trim()?.take(80)) else if (fan.loading) "…" else fan.error, enabled = ok && !actions.isBusy("fan"))
    }
}

/** USB zvukovka (DAC): stav a oprava přes `reset_usb` na RPi. Restart RPi jen po potvrzení. */
@Composable
private fun UsbCard(actions: Actions, confirm: ConfirmState, showOutput: (Pair<String, String>) -> Unit) {
    val g = LocalGraph.current
    val usb = rememberLoad("usb") { g.api.system("usb") }
    val state = usb.data?.get("state").str
    val text = usb.data?.get("text").str.orEmpty()
    SectionCard("USB / DAC", Icons.Default.Usb) {
        when {
            usb.loading && usb.data == null -> Note("Zjišťuji…")
            usb.error != null && usb.data == null -> Note(usb.error!!, NoteKind.ERR)
            state == "ok" -> Note("DAC je připojený a funguje.", NoteKind.OK)
            state == "card_missing" -> Note("DAC je na USB, ale chybí zvuková karta – oprav tlačítkem níže (bez restartu).", NoteKind.WARN)
            state == "no_device" -> Note("Na USB není žádný DAC. Vytáhni konektor a zasuň ho jedním pevným pohybem. Když to nepomůže, port oživí jen restart RPi.", NoteKind.ERR)
            else -> Note(text.lines().lastOrNull { it.isNotBlank() }?.let { raw(it) } ?: "Neznámý stav", NoteKind.WARN)
        }
        Buttons {
            OutlinedButton(enabled = !usb.loading, onClick = { usb.reload() }) { Icon(Icons.Default.Refresh, null); cz.rpicore.app.ui.components.Gap(); Text("Zkontrolovat") }
            if (state == "card_missing") Button(enabled = !actions.isBusy("usb"), onClick = {
                actions.run("usb", refresh = false, onDone = { r ->
                    actions.toast(if ((r as? JsonObject)?.get("fixed").bool == true) "DAC je zpátky" else "Nepomohlo – zkus přepojit konektor")
                    usb.reload() }) { g.api.system("usb_reset") }
            }) { Icon(Icons.Default.Build, null); cz.rpicore.app.ui.components.Gap(); Text("Opravit") }
            if (state == "no_device") Button(enabled = !actions.isBusy("pi"), onClick = {
                confirm.ask("Restartovat Raspberry Pi?", "Oživí USB port. RPi bude asi minutu nedostupné.") {
                    actions.run("pi", "RPi se restartuje…") { g.api.system("reboot") } }
            }) { Icon(Icons.Default.RestartAlt, null); cz.rpicore.app.ui.components.Gap(); Text("Restart RPi") }
            TextButton(enabled = text.isNotBlank(), onClick = { showOutput("USB / DAC" to text) }) { Text("Podrobnosti") }
        }
    }
}

/** Přepínače skriptu `mytail` na RPi (Tailscale Funnel / LAN access / exit node). */
internal object Mytail {
    data class Item(val key: String, val title: String, val desc: String)
    val items = listOf(
        Item("funnel", "Funnel", "RPIcore veřejně na internetu (https, port 8443), jen s heslem"),
        Item("lan", "LAN access", "Domácí síť (LAN) přes tailnet"),
        Item("exit", "Exit node", "RPi jako výstupní uzel pro internet"),
    )

    /** Varování před akcí, která může někoho odříznout nebo něco zveřejnit. */
    fun warning(key: String, on: Boolean): String? = when {
        key == "funnel" && on -> "Funnel zveřejní panel RPIcore na internetu (https, port 8443). Chrání ho jen heslo, měj ho dlouhé."
        key == "lan" && !on -> "Kdo se do domácí sítě připojuje přes Tailscale (např. WLED), ztratí přístup."
        key == "exit" && !on -> "Zařízení, která přes RPi chodí na internet, přijdou o spojení."
        else -> null
    }
}

@Composable
private fun MytailCard(actions: Actions, confirm: ConfirmState, showOutput: (Pair<String, String>) -> Unit) {
    val g = LocalGraph.current
    val res = rememberLoad("mytail") { g.api.system("mytail") }
    val txt = res.data?.get("raw").str.orEmpty()
    val busy = actions.isBusy("mytail")
    SectionCard("Tailscale (mytail)", Icons.Default.VpnLock) {
        Note(when {
            res.loading -> "Načítám stav…"
            res.data == null -> res.error ?: "mytail na RPi nenalezen nebo vrátil neznámý výstup."
            else -> "Volá „mytail“ na RPi. Změna trvá pár sekund."
        })
        Mytail.items.forEach { item ->
            ToggleRow(item.title, res.data?.get(item.key).bool == true, { on ->
                val go = {
                    actions.run("mytail", item.title + if (on) " zapnut" else " vypnut", refresh = false, onDone = { res.reload() }) { g.api.system("mytail_set", item.key, on) }
                }
                val w = Mytail.warning(item.key, on)
                if (w != null) confirm.ask((if (on) "Zapnout " else "Vypnout ") + item.title + "?", w) { go() } else go()
            }, subtitle = item.desc, enabled = res.data != null && !busy && !res.loading)
        }
        OutlinedButton(onClick = { showOutput("Tailscale (mytail)" to txt) }, enabled = txt.isNotBlank()) {
            Icon(Icons.Default.Search, null); cz.rpicore.app.ui.components.Gap(); Text("Podrobný stav") }
    }
}

// ---------------------------------------------------------------- Generický modul

/** Co je potřeba k nahlédnutí do nastavení modulu; v tom od panelu jsou hesla a přístup. */
private fun lookNeeds(name: String) = if (name == "webui") Perm.ADMIN else "${Perm.READ}:$name"

@Composable
fun GenericModuleScreen(name: String) {
    StatusLease(5_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader(name, s, actions)
    Pages.moduleDesc(name, s)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (s?.can(lookNeeds(name)) != true) { if (s != null) LockedCard(lookNeeds(name)); return }
    val cfg = rememberLoad(name) { g.api.config(name) }
    SectionCard("Konfigurace", Icons.Default.Tune) {
        cfg.data?.let { Mono(raw(it.resultText())) } ?: cfg.error?.let { ErrorCard(it) { cfg.reload() } } ?: Loading()
    }
}
