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
        val pages = Pages.all.filter { it.section == sec && it.route !in bottom && Pages.visible(it, s) }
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
    val extra = s?.let { (it.available + it.modules.keys).toSet() - known }.orEmpty().sorted()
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
    val url = st.wledUrl.trim().ifBlank { null }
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
    if (st.can(Perm.CONSOLE)) SectionCard("Ovládání", Icons.Default.PowerSettingsNew) {
        ListRow("Restart RPIcore", "Restartuje službu – appka se po chvíli sama připojí", Icons.Default.RestartAlt, onClick = {
            confirm.ask("Restartovat RPIcore?", "Všechny moduly se na chvíli zastaví (krmení, nahrávání, hudba).") { actions.run("srv", "Restartuji…") { g.api.server("restart") } } })
        ListRow("Zastavit RPIcore", "systemd ho do 10 s znovu spustí", Icons.Default.Stop, iconTint = MaterialTheme.colorScheme.error, onClick = {
            confirm.ask("Zastavit RPIcore?") { actions.run("srv", "Zastavuji…") { g.api.server("shutdown") } } })
        ListRow("Restart RPi", "systemctl reboot", Icons.Default.RestartAlt, onClick = {
            confirm.ask("Restartovat Raspberry Pi?", "RPi bude asi minutu nedostupné.") { actions.run("pi", "RPi se restartuje…") { runCatching { g.api.shell("systemctl reboot", 15_000) } } } })
        ListRow("Vypnout RPi", "systemctl poweroff – zapnout půjde jen fyzicky", Icons.Default.PowerSettingsNew, iconTint = MaterialTheme.colorScheme.error, onClick = {
            confirm.ask("Vypnout Raspberry Pi?", "Zapnout ho půjde jen fyzicky (odpojením napájení).") { actions.run("pi", "RPi se vypíná…") { runCatching { g.api.shell("systemctl poweroff", 15_000) } } } })
    }
    if (st.can(Perm.CONFIG)) PasswordCard(actions)
    if (st.can(Perm.CONSOLE)) FanCard(actions)
    if (st.can(Perm.CONSOLE)) UsbCard(actions, confirm) { out = it }
    if (st.can(Perm.CONSOLE)) MytailCard(actions, confirm) { out = it }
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
                Text("Přegenerovat portál") }
        }
    }
}

@Composable
private fun FanCard(actions: Actions) {
    val g = LocalGraph.current
    val fan = rememberLoad("fan") { g.api.shell("rpifan status 2>&1", 20_000) }
    val ok = fan.data?.get("exit_code").int == 0
    val txt = fan.data?.get("stdout").str?.trim().orEmpty()
    SectionCard("Ventilátor (rpifan)", Icons.Default.Air) {
        Note("Volá jen „rpifan on/off“. Nad 50 °C se rpifan sám vrátí do automatiky.")
        ToggleRow("Ventilátor", ok && Regex("""\b(on|manual)\b""", RegexOption.IGNORE_CASE).containsMatchIn(txt), { on ->
            actions.run("fan", "Ventilátor " + if (on) "zapnut" else "vypnut", refresh = false, onDone = { fan.reload() }) {
                val r = g.api.shell("rpifan ${if (on) "on" else "off"} 2>&1", 20_000)
                if (r["exit_code"].int != 0) throw IllegalStateException("Chyba: " + raw(r["stdout"].str))
            }
        }, subtitle = if (fan.loading) "…" else if (ok) raw(txt.take(80)) else "rpifan nenalezen", enabled = ok && !actions.isBusy("fan"))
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

    /** Výstup `mytail status` → stav přepínačů; null, když výstup nemá očekávané sekce. */
    fun parse(text: String): Map<String, Boolean>? {
        val heads = listOf("Funnel", "LAN access", "Exit node")
        val idx = heads.map { h -> Regex("(?m)^" + Regex.escape(h) + ":").find(text)?.range?.first ?: return null }
        fun sec(i: Int): String = text.substring(idx[i], idx.filter { it > idx[i] }.minOrNull() ?: text.length)
        return mapOf(
            "funnel" to sec(0).contains("Funnel on", ignoreCase = true),
            "lan" to sec(1).contains("ZAPNUT"),
            "exit" to sec(2).contains("ZAPNUT"),
        )
    }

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
    val res = rememberLoad("mytail") { g.api.shell("mytail status 2>&1", 30_000) }
    val txt = res.data?.get("stdout").str.orEmpty()
    val state = if (res.data?.get("exit_code").int == 0) Mytail.parse(txt) else null
    val busy = actions.isBusy("mytail")
    SectionCard("Tailscale (mytail)", Icons.Default.VpnLock) {
        Note(when {
            res.loading -> "Načítám stav…"
            state == null -> "mytail na RPi nenalezen nebo vrátil neznámý výstup."
            else -> "Volá „mytail“ na RPi. Změna trvá pár sekund."
        })
        Mytail.items.forEach { item ->
            ToggleRow(item.title, state?.get(item.key) == true, { on ->
                val go = {
                    actions.run("mytail", item.title + if (on) " zapnut" else " vypnut", refresh = false, onDone = { res.reload() }) {
                        val r = g.api.shell("mytail ${item.key} ${if (on) "on" else "off"} 2>&1", 60_000)
                        if (r["exit_code"].int != 0) throw IllegalStateException("Chyba: " + raw(r["stdout"].str))
                    }
                }
                val w = Mytail.warning(item.key, on)
                if (w != null) confirm.ask((if (on) "Zapnout " else "Vypnout ") + item.title + "?", w) { go() } else go()
            }, subtitle = item.desc, enabled = state != null && !busy && !res.loading)
        }
        OutlinedButton(onClick = { showOutput("Tailscale (mytail)" to txt) }, enabled = txt.isNotBlank()) {
            Icon(Icons.Default.Search, null); cz.rpicore.app.ui.components.Gap(); Text("Podrobný stav") }
    }
}

// ---------------------------------------------------------------- Přístup (ACL)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AclScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    val confirm = rememberConfirm()
    if (s?.can(Perm.CONFIG) == false) { LockedCard(Perm.CONFIG); return }
    val acl = rememberLoad("acl") { g.api.acl().obj ?: JsonObject(emptyMap()) }
    val d = acl.data ?: run { acl.error?.let { ErrorCard(it) { acl.reload() } } ?: Loading(); return }
    val meta = d["meta"].obj
    val all = d["all_perms"].strings().ifEmpty { Perm.ALL }
    val label = { p: String -> Perm.LABELS[p] ?: p }
    // Oprávnění se ukládají hned po klepnutí. Rychle za sebou platí poslední stav; když uložit nejde, vrátí se ten ze serveru.
    fun save(op: String, body: Map<String, Any?>) =
        actions.latest("acl:$op:${body["ip"]}", body, "Uloženo", refresh = true, onDone = { acl.refresh() }, onFail = { acl.revert() }) { g.api.aclPost(op, it) }
    fun post(op: String, body: Map<String, Any?>, msg: String) = actions.run("acl:$op", msg, onDone = { acl.reload() }) { g.api.aclPost(op, body) }

    key(acl.version) {
        var mode by remember { mutableStateOf(meta?.get("mode").str ?: "acl") }
        var defRole by remember { mutableStateOf(meta?.get("default_role").str ?: "default") }
        val defPerms = remember { meta?.get("default_perms").strings().orEmpty().toMutableStateList() }
        fun saveMeta() = save("meta", mapOf("mode" to mode, "default_role" to defRole, "default_perms" to defPerms.toList()))
        val entries = d["entries"].objects()
        val me = entries.firstOrNull { it["ip"].str == s?.clientIp }
        /** S touhle rolí by si zařízení samo zamklo tuhle stránku. Dokud není jiný admin, má plný přístup každý přihlášený. */
        fun loses(role: String, perms: List<String>, defaults: List<String> = defPerms, m: String = mode) =
            m == "acl" && role != "admin" && Perm.CONFIG !in (if (role == "custom") perms else defaults) &&
                entries.any { it["role"].str == "admin" && it !== me }
        fun guard(loses: Boolean, go: () -> Unit) { if (loses) confirm.ask("Odebrat přístup svému zařízení?", LOSE_ACCESS, action = go) else go() }
        val myRole = me?.get("role").str ?: "default"
        val myPerms = me?.get("perms").strings().orEmpty()

        if (mode == "acl" && d["has_admin"].bool == false) Note("Zatím není žádná admin IP – dokud ji nenastavíš, má každý přihlášený plný přístup. Nastav níže své zařízení (označené „ty“) jako Admin.", NoteKind.WARN)
        SectionCard("Režim přístupu", Icons.Default.Lock) {
            listOf(Triple("acl", "IP oprávnění", "Role podle IP adresy; admin IP nepotřebuje heslo."), Triple("login_only", "Jen heslo", "Každý se musí přihlásit, pak má plný přístup."),
                Triple("open", "Otevřeno", "Bez hesla – jen do důvěryhodné sítě!")).forEach { (v, l, desc) ->
                ListRow(l, desc, leading = { RadioButton(mode == v, null) }, onClick = {
                    if (v == mode) return@ListRow
                    if (v == "open") confirm.ask("Režim „Otevřeno“?", "Pustí do panelu kohokoli bez hesla. Opravdu?") { mode = v; saveMeta() }
                    else guard(loses(myRole, myPerms, m = v)) { mode = v; saveMeta() }
                })
            }
            if (mode == "acl") {
                Choice("Výchozí role pro nové IP", listOf("default" to "Výchozí (vybraná oprávnění níže)", "custom" to "Vlastní", "admin" to "Admin (plný přístup bez hesla)"), defRole) {
                    if (it == "admin") confirm.ask("Admin pro nové IP?", "Role Admin pro novou IP pustí kohokoli z nové adresy bez hesla.") { defRole = it; saveMeta() } else { defRole = it; saveMeta() } }
                Text("Výchozí oprávnění (po přihlášení)", style = MaterialTheme.typography.labelLarge)
                PermChips(all, defPerms, label, { new, go -> guard(loses(myRole, myPerms, new), go) }) { saveMeta() }
                Note("Výchozí role platí jen pro nové IP. Výchozí oprávnění platí hned pro všechna zařízení s rolí Výchozí.")
            }
        }
        SectionCard("Zařízení podle IP", Icons.Default.People) {
            if (entries.isEmpty()) Empty("Zatím žádné IP")
            entries.forEach { e ->
                val ip = e["ip"].str; val own = ip == s?.clientIp
                AclEntry(e, all, label, own, { role, perms, go -> guard(own && loses(role, perms), go) }, { body -> save("set", body) },
                    { lbl -> post("label", mapOf("ip" to ip, "label" to lbl), "Popis uložen") },
                    { confirm.ask("Smazat adresu ${raw(ip)} ze seznamu?", if (own && loses(defRole, defPerms)) LOSE_ACCESS else "") { post("delete", mapOf("ip" to ip), "Smazáno") } })
            }
        }
    }
    confirm.Dialog()
}

private const val LOSE_ACCESS = "Tahle stránka se ti může zamknout. Vrátit to pak půjde jen ze zařízení s rolí Admin."

/** [ask] se volá se seznamem po změně a změnu provede, až když ji potvrdí. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermChips(all: List<String>, sel: MutableList<String>, label: (String) -> String, ask: (List<String>, () -> Unit) -> Unit = { _, go -> go() }, onChange: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        all.forEach { p -> FilterChip(p in sel, { ask(if (p in sel) sel - p else sel + p) { if (p in sel) sel.remove(p) else sel.add(p); onChange() } }, { Text(label(p)) }) }
    }
}

@Composable
private fun AclEntry(e: JsonObject, all: List<String>, label: (String) -> String, me: Boolean, guard: (String, List<String>, () -> Unit) -> Unit, onSet: (Map<String, Any?>) -> Unit, onLabel: (String) -> Unit, onDelete: () -> Unit) {
    val ip = e["ip"].str.orEmpty()
    var role by remember(ip) { mutableStateOf(e["role"].str ?: "default") }
    val perms = remember(ip) { e["perms"].strings().toMutableStateList() }
    var lbl by remember(ip) { mutableStateOf(e["label"].str.orEmpty()) }
    val saved = e["label"].str.orEmpty()
    var open by androidx.compose.runtime.saveable.rememberSaveable(ip) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { open = !open }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (me) Icons.Default.Star else Icons.Default.Public, null, tint = if (me) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) { if (saved.isBlank()) Mono(raw(ip)) else androidx.compose.material3.Text(saved, style = MaterialTheme.typography.bodyLarge)
                    if (me) { Spacer(Modifier.width(6.dp)); Badge("ty") } }
                if (saved.isNotBlank()) Mono(raw(ip))
                Text("${fmtDate(e["last_seen"].str)} · ${e["count"].int ?: 0}×", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Badge(when (role) { "admin" -> "Admin"; "custom" -> "Vlastní"; else -> "Výchozí" }, if (role == "admin") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (open) "Sbalit" else "Rozbalit", Modifier.padding(start = 8.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) {
        Field("Popis", lbl, { lbl = it }, placeholder = "např. můj mobil")
        if (lbl != (e["label"].str.orEmpty())) TextButton(onClick = { onLabel(lbl) }) { Text("Uložit popis") }
        Choice("Role", listOf("default" to "Výchozí", "custom" to "Vlastní", "admin" to "Admin"), role) { guard(it, perms) { role = it; onSet(mapOf("ip" to ip, "role" to it, "perms" to perms.toList())) } }
        if (role == "custom") PermChips(all, perms, label, { new, go -> guard(role, new, go) }) { onSet(mapOf("ip" to ip, "role" to role, "perms" to perms.toList())) }
        TextButton(onClick = onDelete) { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(6.dp)); Text("Smazat", color = MaterialTheme.colorScheme.error) }
        }
        Divider()
    }
}

// ---------------------------------------------------------------- Generický modul

@Composable
fun GenericModuleScreen(name: String) {
    StatusLease(5_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader(name, s, actions)
    Pages.moduleDesc(name, s)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (s?.can(Perm.CONFIG) != true) return
    val cfg = rememberLoad(name) { g.api.config(name) }
    SectionCard("Konfigurace", Icons.Default.Tune) {
        cfg.data?.let { Mono(raw(it.resultText())) } ?: cfg.error?.let { ErrorCard(it) { cfg.reload() } } ?: Loading()
    }
}
