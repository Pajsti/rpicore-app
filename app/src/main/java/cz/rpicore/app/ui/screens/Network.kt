package cz.rpicore.app.ui.screens

import cz.rpicore.app.ui.i18n.Icon
import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.net.RequestClass
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val IDEMP = RequestClass.IDEMPOTENT_WRITE
internal val UNSAFE_ = RequestClass.UNSAFE

/** Výsledek RPC jako text pro dialog (řetězec přímo, jinak formátovaný JSON). */
fun Any?.resultText(): String = when (this) {
    null -> "OK"
    is JsonPrimitive -> content
    is JsonElement -> PrettyJson.encodeToString(JsonElement.serializer(), this)
    else -> toString()
}

/** Společný rámec stránek, které vyžadují `config` (jako `lockedPage('config')` ve WebUI). */
@Composable
fun ConfigModulePage(name: String, content: @Composable (cfg: JsonObject, running: Boolean, actions: Actions, reload: () -> Unit) -> Unit) {
    StatusLease(5_000)
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    ModuleHeader(name, s, actions)
    if (s?.can(Perm.CONFIG) == false) { LockedCard(Perm.CONFIG); return }
    val running = s?.running(name) == true
    val cfg = rememberLoad(name, running) { g.api.config(name).obj ?: JsonObject(emptyMap()) }
    val c = cfg.data
    when {
        c != null -> key(cfg.version) { content(c, running, actions) { cfg.refresh() } }
        cfg.error != null -> ErrorCard(cfg.error!!) { cfg.reload() }
        else -> Loading()
    }
}

fun csv(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

@Composable
fun NetworkScreen() = ConfigModulePage("network") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val ph = cfg["pihole"].obj; val vpn = cfg["vpn"].obj; val hs = cfg["hotspot"].obj
    var out by remember { mutableStateOf<Pair<String, String>?>(null) }
    val nav = LocalNav.current

    // ---- Pi-hole
    var up by remember { mutableStateOf((ph?.get("upstream_dns").strings().ifEmpty { listOf("8.8.8.8", "1.1.1.1") }).joinToString(", ")) }
    var phPw by remember { mutableStateOf("") }
    val stats = rememberLoad("ph", enabled = running) { g.api.call("network", "pihole_status").obj }
    SectionCard("Pi-hole", Icons.Default.Shield) {
        stats.data?.let { s ->
            if (s["installed"].bool == false) Note("Pi-hole není nainstalovaný.", NoteKind.WARN)
            else {
                val st = s["stats"]
                val nf = java.text.NumberFormat.getIntegerInstance(cz.rpicore.app.core.i18n.I18n.locale)
                KeyValue("Blokované domény", nf.format(st["domains_blocked"].long ?: 0))
                KeyValue("Dotazy", nf.format(st["dns_queries"].long ?: 0))
                KeyValue("Zablokováno", fmt(st["ads_percent"].double ?: 0.0, 1, " %"))
                KeyValue("FTL", if (s["ftl_active"].bool == true) "běží" else "stojí")
            }
        }
        Field("Upstream DNS servery", up, { up = it }, hint = "Oddělené čárkou.")
        Field("Heslo Pi-hole (v6, pro statistiky)", phPw, { phPw = it }, password = true, hint = if (ph?.get("web_password").str.isNullOrEmpty()) null else "Uložené heslo zůstane, pokud pole necháš prázdné.")
        Buttons {
            Button(onClick = {
                val list = csv(up)
                actions.run("ph", "Uloženo") {
                    g.api.setConfig("network", buildMap { put("pihole.upstream_dns", list); if (phPw.isNotEmpty()) put("pihole.web_password", phPw) })
                    if (running) g.api.call("network", "pihole_set_upstream", list, cls = IDEMP)
                }
            }) { Text("Uložit") }
            if (running) {
                OutlinedButton(enabled = !actions.isBusy("grav"), onClick = { actions.toast("Aktualizuji seznamy (může trvat i minutu)…")
                    actions.run("grav", refresh = false, onDone = { out = "Pi-hole" to it.resultText(); stats.reload() }) { g.api.call("network", "pihole_gravity_update", cls = IDEMP, timeoutMs = 180_000) } }) { Text("Aktualizovat seznamy") }
                OutlinedButton(onClick = { actions.run("phd", refresh = false, onDone = { out = "Pi-hole" to it.resultText(); delay(1500); stats.reload() }) { g.api.call("network", "pihole_disable", 300, cls = IDEMP) } }) { Text("Pauza 5 min") }
                OutlinedButton(onClick = { actions.run("phe", refresh = false, onDone = { out = "Pi-hole" to it.resultText(); delay(1500); stats.reload() }) { g.api.call("network", "pihole_enable", cls = IDEMP) } }) { Text("Zapnout") }
            }
            FilledTonalButton(onClick = { nav("pihole") }) { Icon(Icons.Default.OpenInNew, null); cz.rpicore.app.ui.components.Gap(); Text("Admin") }
        }
    }

    // ---- WireGuard
    var vEn by remember { mutableStateOf(vpn?.get("enabled").bool == true) }
    var vIf by remember { mutableStateOf(vpn?.get("interface").str ?: "wg0") }
    var vPort by remember { mutableStateOf(vpn?.get("port").str ?: "51820") }
    var vSub by remember { mutableStateOf(vpn?.get("subnet").str ?: "10.8.0.0/24") }
    var vSip by remember { mutableStateOf(vpn?.get("server_ip").str ?: "10.8.0.1") }
    var vEp by remember { mutableStateOf(vpn?.get("endpoint").str.orEmpty()) }
    var peerName by remember { mutableStateOf<String?>(null) }
    var peerCfg by remember { mutableStateOf<Pair<String, String>?>(null) }
    val confirm = rememberConfirm()
    SectionCard("WireGuard VPN", Icons.Default.Key) {
        ToggleRow("VPN server", vEn, { vEn = it }, "Telefon se připojí k RPi přes aplikaci WireGuard.")
        Field("Rozhraní", vIf, { vIf = it })
        Field("Port", vPort, { vPort = it.filter(Char::isDigit) }, number = true)
        Field("Podsíť", vSub, { vSub = it })
        Field("IP serveru", vSip, { vSip = it })
        Field("Veřejná adresa (endpoint)", vEp, { vEp = it }, placeholder = "moje.ddns.net", hint = "Doplní se do klientských configů.")
        Buttons {
            Button(onClick = { actions.run("vpn", "Uloženo – restartuj modul Síť") { g.api.setConfig("network", mapOf("vpn.enabled" to vEn, "vpn.interface" to vIf,
                "vpn.port" to (vPort.toIntOrNull() ?: 51820), "vpn.subnet" to vSub, "vpn.server_ip" to vSip, "vpn.endpoint" to vEp.trim())) } }) { Text("Uložit") }
            FilledTonalButton(onClick = { if (!running) actions.toast("Nejdřív spusť modul Síť") else peerName = "" }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Nový klient") }
        }
        Divider()
        val peers = vpn?.get("peers").objects()
        if (peers.isEmpty()) Empty("Zatím žádní klienti")
        peers.forEach { p ->
            val n = p["name"].str.orEmpty()
            ListRow(raw(n), raw(p["ip"].str), Icons.Default.Key) {
                SmallIconButton(Icons.Default.Delete, "Odebrat", { confirm.ask("Odebrat VPN klienta ${raw(n)}?") { actions.run("peer", "Odebráno", onDone = { reload() }) { g.api.call("network", "remove_vpn_peer", n, cls = IDEMP) } } })
            }
        }
    }
    peerName?.let { cur ->
        AlertDialog(onDismissRequest = { peerName = null }, title = { Text("Nový VPN klient") },
            text = { Field("Název klienta", cur, { peerName = it }, placeholder = "telefon") },
            confirmButton = { TextButton(enabled = cur.isNotBlank(), onClick = {
                val n = cur.trim(); peerName = null
                actions.run("gen", refresh = false, onDone = { r -> peerCfg = n to (r as? JsonElement)?.get("config").str.orEmpty(); reload() }) { g.api.call("network", "generate_vpn_peer", n, cls = UNSAFE_) }
            }) { Text("Vytvořit") } },
            dismissButton = { TextButton(onClick = { peerName = null }) { Text("Zrušit") } })
    }
    peerCfg?.let { (n, c) -> PeerConfigDialog(n, c) { peerCfg = null } }

    // ---- Hotspot
    var hEn by remember { mutableStateOf(hs?.get("enabled").bool == true) }
    var ssid by remember { mutableStateOf(hs?.get("ssid").str ?: "rpicore-hotspot") }
    var hPw by remember { mutableStateOf(hs?.get("password").str.orEmpty()) }
    var ch by remember { mutableStateOf(hs?.get("channel").str ?: "6") }
    var hIp by remember { mutableStateOf(hs?.get("ip").str ?: "192.168.50.1") }
    SectionCard("Wi-Fi hotspot", Icons.Default.Wifi) {
        Note("Potřebuje dvě rozhraní (eth0 pro internet + wlan0 pro hotspot).")
        ToggleRow("Hotspot", hEn, { hEn = it })
        Field("SSID", ssid, { ssid = it })
        Field("Heslo", hPw, { hPw = it }, password = true, hint = "8–63 znaků bez diakritiky.")
        Field("Kanál", ch, { ch = it.filter(Char::isDigit) }, number = true, hint = "1–13")
        Field("IP hotspotu", hIp, { hIp = it })
        Button(onClick = {
            if (ssid.isBlank()) { actions.toast("Zadej název Wi-Fi (SSID)"); return@Button }
            // ••• = uložené heslo zůstane
            if ((hPw.isNotEmpty() || hEn) && hPw != "•••" && !Regex("[ -~]{8,63}").matches(hPw)) { actions.toast("Heslo hotspotu musí mít 8–63 znaků bez diakritiky"); return@Button }
            actions.run("hs", "Uloženo – projeví se po restartu modulu") { g.api.setConfig("network", mapOf("hotspot.enabled" to hEn, "hotspot.ssid" to ssid,
                "hotspot.password" to hPw, "hotspot.channel" to (ch.toIntOrNull() ?: 6).coerceIn(1, 13), "hotspot.ip" to hIp)) }
        }) { Text("Uložit") }
    }

    WolCard(actions)
    confirm.Dialog()
    out?.let { (t, x) -> OutputDialog(t, raw(x), { out = null }) }
}

@Composable
fun PeerConfigDialog(name: String, config: String, onDismiss: () -> Unit) {
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    OutputDialog("Konfigurace pro ${raw(name)}", raw(config), onDismiss) {
        Note("Soukromý klíč se zobrazuje jen teď – ulož si config (nebo ho zkopíruj do aplikace WireGuard).", NoteKind.WARN, Modifier.padding(top = 8.dp))
        Buttons {
            TextButton(onClick = { clip.setText(AnnotatedString(config)) }) { Text("Kopírovat") }
            TextButton(onClick = {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "$name.conf").putExtra(Intent.EXTRA_TEXT, config), tr("Sdílet ${raw(name)}.conf")))
            }) { Text("Sdílet .conf") }
        }
    }
}

@Composable
private fun WolCard(actions: Actions) {
    val g = LocalGraph.current
    val devs = rememberLoad("wol") { g.api.wolDevices()["devices"].objects() }
    var mac by remember { mutableStateOf("") }
    var bc by remember { mutableStateOf("255.255.255.255") }
    var name by remember { mutableStateOf("") }
    fun wake(m: String, b: String?) {
        if (m.isBlank()) { actions.toast("Zadej MAC"); return }
        actions.run("wake:$m", refresh = false, onDone = { r -> actions.toast((r as? JsonObject)?.get("message").str ?: "Odesláno") }) { g.api.wolWake(m.trim(), b ?: "255.255.255.255") }
    }
    SectionCard("Wake-on-LAN", Icons.Default.PowerSettingsNew) {
        Field("MAC adresa", mac, { mac = it.uppercase() }, placeholder = "AA:BB:CC:DD:EE:FF", mono = true)
        Field("Broadcast", bc, { bc = it })
        Field("Název (pro uložení)", name, { name = it }, placeholder = "Herní PC")
        Buttons {
            Button(onClick = { wake(mac, bc) }) { Icon(Icons.Default.Bolt, null); cz.rpicore.app.ui.components.Gap(); Text("Probudit") }
            OutlinedButton(onClick = { actions.run("wolsave", "Uloženo", refresh = false, onDone = { devs.reload() }) { g.api.wolSave(mac.trim(), name.trim(), bc.trim()) } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Uložit zařízení") }
        }
        Divider()
        val l = devs.data.orEmpty()
        if (l.isEmpty() && !devs.loading) Empty("Žádná uložená zařízení")
        l.forEach { d ->
            val m = d["mac"].str.orEmpty()
            ListRow(raw(d["name"].str.orEmpty().ifBlank { m }), raw(m), Icons.Default.Computer, mono = false) {
                FilledTonalButton(onClick = { wake(m, d["broadcast"].str) }) { Text("Probudit") }
                SmallIconButton(Icons.Default.Delete, "Smazat", { actions.run("woldel", refresh = false, onDone = { devs.reload() }) { g.api.wolDelete(m) } })
            }
        }
    }
}

// ---------------------------------------------------------------- Úložiště

@Composable
fun StorageScreen() = ConfigModulePage("storage") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val smb = cfg["smb"].obj
    val confirm = rememberConfirm()
    var en by remember { mutableStateOf(smb?.get("enabled").bool == true) }
    var wg by remember { mutableStateOf(smb?.get("workgroup").str ?: "RPICORE") }
    var ss by remember { mutableStateOf(smb?.get("server_string").str ?: "rpicore NAS") }
    SectionCard("Samba (sdílení v síti)", Icons.Default.Storage) {
        ToggleRow("Samba", en, { en = it }, "Sdílené složky uvidíš ve Windows jako ${raw("\\\\" + (g.server.status.value?.host?.hostname ?: "RPIcore"))}")
        Field("Pracovní skupina", wg, { wg = it })
        Field("Popis serveru", ss, { ss = it })
        Button(onClick = { actions.run("smb", "Uloženo", onDone = { r -> if (r != null && r !is Unit) actions.toast(r.resultText()) }) {
            g.api.setConfig("storage", mapOf("smb.enabled" to en, "smb.workgroup" to wg, "smb.server_string" to ss))
            if (running) g.api.call("storage", "apply_smb", cls = IDEMP, timeoutMs = 60_000) else null
        } }) { Text("Uložit a použít") }
    }
    var u by remember { mutableStateOf("") }; var pw by remember { mutableStateOf("") }
    val users = rememberLoad("smbusers", running) { if (running) g.api.call("storage", "list_smb_users").objects() else null }
    SectionCard("Uživatelé Samby", Icons.Default.People, actions = {
        if (running) SmallIconButton(Icons.Default.Refresh, "Obnovit", { users.reload() })
    }) {
        val list = users.data
        when {
            !running -> Text("Seznam uživatelů vyžaduje spuštěný modul Úložiště.", style = MaterialTheme.typography.bodySmall)
            list == null && users.error != null -> ErrorCard(users.error!!) { users.reload() }
            list == null -> Loading()
            list.isEmpty() -> Empty("Zatím žádní uživatelé")
        }
        list.orEmpty().forEach { usr ->
            val n = usr["name"].str.orEmpty()
            val sys = usr["system"].bool == true; val nologin = usr["nologin"].bool == true
            val shares = usr["shares"].arr?.mapNotNull { it.str }.orEmpty()
            ListRow(raw(n), listOfNotNull(if (!sys) "bez systémového účtu" else if (nologin) "účet jen pro Sambu" else "systémový účet s přihlášením",
                shares.takeIf { it.isNotEmpty() }?.let { "sdílení: " + raw(it.joinToString(", ")) }).joinToString(" · "), Icons.Default.Person) {
                SmallIconButton(Icons.Default.Delete, "Smazat uživatele", {
                    confirm.ask("Smazat uživatele ${raw(n)}?", "Přestane se přihlašovat ke sdíleným složkám." + if (sys && nologin) " Smaže se i jeho systémový účet bez přihlášení." else "") {
                        actions.run("smbrm", "Uživatel ${raw(n)} smazán", onDone = { users.reload(); reload() }) { g.api.call("storage", "remove_smb_user", n, sys && nologin, cls = RequestClass.UNSAFE) }
                    }
                })
            }
        }
        Divider()
        Field("Uživatel", u, { u = it.trim() })
        Field("Heslo", pw, { pw = it }, password = true)
        Button(enabled = running, onClick = { actions.run("smbu", "Uživatel nastaven", onDone = { pw = ""; users.reload() }) { g.api.call("storage", "add_smb_user", u, pw, cls = IDEMP) } }) { Text("Přidat / změnit heslo") }
    }
    var sn by remember { mutableStateOf("") }; var sp by remember { mutableStateOf("") }
    var pub by remember { mutableStateOf(false) }; var wr by remember { mutableStateOf(true) }
    SectionCard("Sdílené složky", Icons.Default.FolderShared) {
        val shares = smb?.get("shares").objects()
        if (shares.isEmpty()) Empty("Žádné sdílené složky")
        shares.forEach { sh ->
            val n = sh["name"].str.orEmpty()
            ListRow(raw(n), "${raw(sh["path"].str)} · ${if (sh["public"].bool == true) "veřejné" else "soukromé"} · ${if (sh["writable"].bool == true) "zápis" else "jen čtení"}", Icons.Default.Folder) {
                SmallIconButton(Icons.Default.Delete, "Odebrat", { confirm.ask("Odebrat sdílení ${raw(n)}?") { actions.run("shrm", "Odebráno", onDone = { reload() }) { g.api.call("storage", "remove_share", n, cls = IDEMP) } } })
            }
        }
        Divider()
        Field("Název", sn, { sn = it }, placeholder = "media")
        Field("Cesta", sp, { sp = it }, placeholder = "/mnt/rpicore/media")
        ToggleRow("Veřejné (bez hesla)", pub, { pub = it })
        ToggleRow("Povolit zápis", wr, { wr = it })
        Button(onClick = { if (!running) actions.toast("Nejdřív spusť modul Úložiště") else actions.run("shadd", "Složka přidána", onDone = { reload() }) {
            g.api.call("storage", "add_share", sn.trim(), sp.trim(), pub, wr, cls = IDEMP) } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat složku") }
    }
    DrivesCard(running, actions)
    confirm.Dialog()
}

@Composable
private fun DrivesCard(running: Boolean, actions: Actions) {
    val g = LocalGraph.current
    var drives by remember { mutableStateOf<List<JsonObject>?>(null) }
    var mounts by remember { mutableStateOf<List<JsonObject>?>(null) }
    val confirm = rememberConfirm()
    fun scan() = actions.run("scan", refresh = false, onDone = { drives = (it as? JsonElement).objects() }) { g.api.call("storage", "scan_usb_drives", timeoutMs = 30_000) }
    fun listMounts() = actions.run("mounts", refresh = false, onDone = { r -> mounts = (r as? JsonElement).objects().filter { val p = it["path"].str.orEmpty(); p.startsWith("/mnt") || p.startsWith("/media") } }) { g.api.call("storage", "list_mounts") }
    fun unmount(p: String) = confirm.ask("Odpojit ${raw(p)}?", "Rozepsané soubory na disku se mohou poškodit.") {
        actions.run("umount", "Odpojeno", onDone = { scan(); listMounts() }) { g.api.call("storage", "unmount", p, cls = IDEMP, timeoutMs = 60_000) } }
    SectionCard("USB disky", Icons.Default.Usb, actions = { TextButton(onClick = { scan() }, enabled = running && !actions.isBusy("scan")) { Text("Hledat") } }) {
        if (!running) Empty("Modul neběží")
        val d = drives
        when {
            d == null -> if (running) Empty("Klikni na „Hledat“.")
            d.isEmpty() -> Empty("Žádné externí disky. Připoj USB disk a zkus znovu.")
            else -> d.forEach { x ->
                ListRow(raw("${x["label"].str ?: x["model"].str ?: x["name"].str} (${x["size"].str.orEmpty()})"),
                    raw("${x["device"].str} · ${x["fstype"].str}") + if (x["mounted"].bool == true) " · " + (x["mountpoint"].str?.let { raw(it) } ?: "připojeno") else "", Icons.Default.Storage) {
                    if (x["mounted"].bool == true) TextButton(onClick = { unmount(x["mountpoint"].str ?: x["device"].str.orEmpty()) }) { Text("Odpojit", color = MaterialTheme.colorScheme.error) }
                    else TextButton(onClick = { actions.run("mount", refresh = false, onDone = { r -> actions.toast("Připojeno do " + raw(r.resultText())); scan() }) {
                        g.api.call("storage", "mount_drive", x["device"].str, x["suggest_path"].str, x["fstype"].str, cls = IDEMP, timeoutMs = 60_000) } }) { Text("Připojit") }
                }
            }
        }
    }
    var dev by remember { mutableStateOf("") }; var path by remember { mutableStateOf("/mnt/rpicore/usb") }; var fs by remember { mutableStateOf("auto") }
    SectionCard("Ruční připojení", Icons.Default.Link) {
        Field("Zařízení", dev, { dev = it }, placeholder = "/dev/sda1", mono = true)
        Field("Cesta", path, { path = it }, mono = true)
        Choice("Souborový systém", listOf("auto", "ext4", "ntfs", "vfat", "exfat").map { it to it }, fs) { fs = it }
        Buttons {
            Button(enabled = running, onClick = { actions.run("mnt", "Připojeno") { g.api.call("storage", "mount", dev, path, fs, cls = IDEMP, timeoutMs = 60_000) } }) { Text("Připojit") }
            OutlinedButton(enabled = running, onClick = { listMounts() }) { Text("Připojené") }
        }
        mounts?.let { l ->
            if (l.isEmpty()) Empty("Nic externího není připojeno")
            l.forEach { m -> ListRow(raw(m["path"].str), raw("${m["device"].str} · ${m["fstype"].str}"), Icons.Default.Link) {
                TextButton(onClick = { unmount(m["path"].str.orEmpty()) }) { Text("Odpojit", color = MaterialTheme.colorScheme.error) } } }
        }
    }
    confirm.Dialog()
}

// ---------------------------------------------------------------- Tunel

@Composable
fun TunnelScreen() = ConfigModulePage("tunnel") { cfg, running, actions, reload ->
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val loaded = s?.modules?.containsKey("tunnel") == true
    val cf = cfg["cloudflare"].obj
    val info = rememberLoad("tinfo", enabled = loaded) { g.api.call("tunnel", "get_status_info").obj }
    val clip = LocalClipboardManager.current
    val confirm = rememberConfirm()
    info.data?.get("public_url").str?.takeIf { it.startsWith("http") }?.let { url ->
        SectionCard("Veřejná adresa", Icons.Default.Public) {
            Mono(raw(url))
            Buttons { TextButton(onClick = { clip.setText(AnnotatedString(url)); actions.toast("Zkopírováno") }) { Text("Kopírovat") } }
        }
    }
    var quick by remember { mutableStateOf<String?>(null) }
    SectionCard("Rychlý tunel (bez účtu)", Icons.Default.Bolt) {
        Note("Vytvoří dočasnou adresu *.trycloudflare.com pro webový panel. Po restartu se změní. Modul Tunel musí být načtený (stačí kliknout Spustit – chybějící účet nevadí).")
        Button(enabled = !actions.isBusy("quick"), onClick = {
            if (!loaded) { actions.toast("Nejdřív spusť modul Tunel"); return@Button }
            confirm.ask("Vytvořit veřejnou adresu?", "Webový panel rpicore bude dostupný z internetu (chráněný heslem).", danger = false) {
                actions.toast("Spouštím tunel (až 40 s)…")
                actions.run("quick", onDone = { r -> quick = r.resultText(); info.reload() }) {
                    // Port panelu na RPi; adresa, přes kterou je appka připojená, může mít jiný (Funnel, tunel).
                    val port = g.api.config("webui")["port"].int ?: 8888
                    g.api.call("tunnel", "quick_tunnel", port, cls = UNSAFE_, timeoutMs = 60_000)
                }
            }
        }) { Text("Vytvořit adresu") }
        quick?.let { Mono(raw(it)) }
    }
    var n by remember { mutableStateOf(cf?.get("tunnel_name").str.orEmpty()) }
    var id by remember { mutableStateOf(cf?.get("tunnel_id").str.orEmpty()) }
    var dom by remember { mutableStateOf(cf?.get("domain").str.orEmpty()) }
    var cr by remember { mutableStateOf(cf?.get("credentials_file").str.orEmpty()) }
    SectionCard("Cloudflare Tunnel", Icons.Default.Link) {
        Field("Název tunelu", n, { n = it }); Field("ID tunelu", id, { id = it }, placeholder = "xxxxxxxx-xxxx-…", mono = true)
        Field("Doména", dom, { dom = it }, placeholder = "doma.mojedomena.cz"); Field("Soubor s přihlašovacími údaji", cr, { cr = it }, mono = true)
        Button(onClick = { actions.run("cf", "Uloženo, restartuji tunel") {
            g.api.setConfig("tunnel", mapOf("cloudflare.tunnel_name" to n, "cloudflare.tunnel_id" to id, "cloudflare.domain" to dom, "cloudflare.credentials_file" to cr))
            g.api.module("restart", "tunnel")
        } }) { Text("Uložit a restartovat") }
    }
    var svc by remember { mutableStateOf("") }; var path by remember { mutableStateOf("") }; var port by remember { mutableStateOf("") }
    SectionCard("Cesty tunelu", Icons.Default.AltRoute) {
        val routes = cf?.get("routes").objects()
        if (routes.isEmpty()) Empty("Žádné cesty")
        routes.forEach { r ->
            val sv = r["service"].str.orEmpty()
            ListRow(raw("$sv  ${r["path"].str.orEmpty()}"), raw("→ localhost:${r["port"].str}"), Icons.Default.Link) {
                SmallIconButton(Icons.Default.Delete, "Odebrat", { confirm.ask("Odebrat cestu ${raw(sv)}?") { actions.run("trm", "Odebráno", onDone = { reload() }) { g.api.call("tunnel", "remove_route", sv, cls = IDEMP) } } })
            }
        }
        Divider()
        Field("Služba", svc, { svc = it }, placeholder = "webui"); Field("Cesta", path, { path = it }, placeholder = "/"); Field("Port", port, { port = it.filter(Char::isDigit) }, number = true, placeholder = "8888")
        Button(onClick = { if (!loaded) actions.toast("Nejdřív načti modul Tunel") else actions.run("tadd", "Cesta přidána", onDone = { reload() }) {
            g.api.call("tunnel", "add_route", svc, path.ifBlank { "/" }, port.toIntOrNull() ?: 0, cls = IDEMP) } }) { Icon(Icons.Default.Add, null); cz.rpicore.app.ui.components.Gap(); Text("Přidat") }
    }
    confirm.Dialog()
}
