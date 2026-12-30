package cz.rpicore.app.ui

import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.model.ModStatus
import cz.rpicore.app.core.model.Modules
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.ui.components.Buttons
import cz.rpicore.app.ui.components.Note
import cz.rpicore.app.ui.components.NoteKind
import cz.rpicore.app.ui.components.SectionCard
import cz.rpicore.app.ui.components.StartStopButtons
import cz.rpicore.app.ui.components.StatusBadge

/**
 * Registr stránek (ARCHITECTURE §9) – zrcadlí `MODS` a `NAV` z dashboard.html. Nový serverový modul bez
 * záznamu se zobrazí jako generická stránka (hlavička + start/stop + konfigurace).
 */
data class PageInfo(
    val route: String, val title: String, val icon: ImageVector, val desc: String = "",
    val section: String? = null, val perm: String? = null, val module: String? = null,
)

object Pages {
    val overview = PageInfo("overview", "Přehled", Icons.Default.Home)
    val feeder = PageInfo("feeder", "Krmítko", cz.rpicore.app.ui.components.RpIcons.Fish, "Krmení rybiček podle plánu", "Domácnost", module = "fishfeeder")
    val camera = PageInfo("camera", "Kamera", Icons.Default.Videocam, "Stream, nahrávání, pohyb", "Domácnost", module = "camera")
    val media = PageInfo("media", "Média", Icons.Default.MusicNote, "MPD, rádio, Spotify, Bluetooth", "Domácnost", module = "media")
    val smarthome = PageInfo("smarthome", "Chytrá domácnost", Icons.Default.Thermostat, "Home Assistant, senzory, MQTT", "Domácnost", module = "smarthome")
    val automation = PageInfo("automation", "Automatizace", Icons.Default.Bolt, "GPIO, pravidla, tlačítka", "Domácnost", module = "automation")
    val wled = PageInfo("wled", "LED pásek", Icons.Default.Lightbulb, "WLED – barvy, efekty, jas", "Domácnost")
    val cast = PageInfo("googlecast", "Google Cast", Icons.Default.Cast, "Chromecast a Google Home", "Domácnost", module = "googlecast")
    val network = PageInfo("network", "Síť", Icons.Default.Public, "Pi-hole, WireGuard, hotspot, WOL", "Síť a služby", module = "network")
    val pihole = PageInfo("pihole", "Pi-hole", Icons.Default.Shield, "Administrace Pi-hole (web)", "Síť a služby")
    val storage = PageInfo("storage", "Úložiště", Icons.Default.Storage, "Samba, USB disky", "Síť a služby", module = "storage")
    val tunnel = PageInfo("tunnel", "Tunel", Icons.Default.Link, "Cloudflare / ngrok / bore", "Síť a služby", module = "tunnel")
    val tailscale = PageInfo("tailscale", "Tailscale", Icons.Default.VpnLock, "Soukromá VPN síť", "Síť a služby", Perm.CONSOLE)
    val utility = PageInfo("utility", "Monitor", cz.rpicore.app.ui.components.RpIcons.Activity, "Statistiky, throttle, cron", "Nástroje", module = "utility")
    val dev = PageInfo("dev", "Vývoj", Icons.Default.Code, "HTTP server, skripty, procesy", "Nástroje", module = "dev")
    val logs = PageInfo("logs", "Logy", Icons.Default.Description, "Log RPIcore, živě", "Nástroje", Perm.LOGS)
    val terminal = PageInfo("terminal", "Terminál", Icons.Default.Terminal, "Příkazy jako root", "Nástroje", Perm.CONSOLE)
    val system = PageInfo("system", "Systém", Icons.Default.Tune, "Restart, heslo, ventilátor", "Správa")
    val acl = PageInfo("acl", "Přístup", Icons.Default.People, "Role a oprávnění zařízení", "Správa", Perm.ADMIN)
    val events = PageInfo("events", "Historie událostí", Icons.Default.Notifications, "Oznámení ze serveru", "Aplikace")
    val settings = PageInfo("settings", "Nastavení", Icons.Default.Settings, "Servery, oznámení, vzhled", "Aplikace")

    val all = listOf(overview, feeder, camera, media, wled, smarthome, automation, cast, network, pihole, storage, tunnel, tailscale,
        utility, dev, logs, terminal, system, acl, events, settings)
    val sections = listOf("Domácnost", "Síť a služby", "Nástroje", "Správa", "Aplikace")
    private val byModule = all.filter { it.module != null }.associateBy { it.module!! }

    fun forModule(name: String) = byModule[name]
    /** What a module without its own screen does. */
    fun moduleDesc(name: String, s: Status?) = if (name == "webui") "Ovládací panel v prohlížeči" else s?.module(name)?.description?.takeIf { it.isNotBlank() }
    fun moduleTitle(name: String) = byModule[name]?.title ?: all.firstOrNull { it.route == name }?.title ?: Modules.title(name)
    fun moduleIcon(name: String) = byModule[name]?.icon ?: if (name == "webui") Icons.Default.Dns else Icons.Default.Hub
    fun moduleRoute(name: String) = byModule[name]?.route ?: "module/$name"

    /** Stránka modulu je pro toho, kdo na ní má co vidět, ostatní podle svého oprávnění. */
    fun visible(p: PageInfo, s: Status?) = s == null || s.can(p.perm) && (p.module == null || s.sees(p.module))
    /** Pi-hole that isn't installed and a WLED strip without an address are left out. */
    fun exists(p: PageInfo, s: Status?, set: cz.rpicore.app.core.data.AppSettings) = when (p) {
        pihole -> s?.pihole != false || set.piholeLocalUrl.isNotBlank() || set.piholeTailscaleUrl.isNotBlank()
        wled -> set.wled.isNotBlank()
        else -> true
    }
    val genericIcon = Icons.Default.Apps
}

/** Hlavička stránky modulu jako `modHeader()` ve WebUI: název, stav, verze, Start/Stop/Restart, Autostart. */
@Composable
fun ModuleHeader(name: String, s: Status?, actions: Actions) {
    val g = LocalGraph.current
    val m = s?.module(name)
    val st = m?.status ?: ModStatus.UNKNOWN
    val can = s?.can("modules:$name") == true
    val confirm = cz.rpicore.app.ui.components.rememberConfirm()
    SectionCard(Pages.moduleTitle(name), Pages.moduleIcon(name), subtitle = listOfNotNull(Pages.forModule(name)?.desc,
        m?.version?.takeIf { it.isNotBlank() }?.let { "v$it" }).joinToString(" · ")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(st)
            Spacer(Modifier.weight(1f))
            if (can) {
                Text("Autostart", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(6.dp))
                Switch(m?.autoStart == true, { on -> actions.run("auto:$name", if (on) "Autostart zapnut" else "Autostart vypnut") { g.api.module(if (on) "autostart_on" else "autostart_off", name) } })
            }
        }
        if (can && name != "webui") Buttons {
            StartStopButtons(st == ModStatus.RUNNING,
                onStart = { actions.run("mod:$name", "${Pages.moduleTitle(name)}: spuštěno") { g.api.module("start", name) } },
                onStop = { confirm.ask("Zastavit ${Pages.moduleTitle(name)}?", danger = false) { actions.run("mod:$name", "${Pages.moduleTitle(name)}: zastaveno") { g.api.module("stop", name) } } },
                onRestart = { actions.run("mod:$name", "${Pages.moduleTitle(name)}: restartováno") { g.api.module("restart", name) } })
        }
        if (st == ModStatus.ERROR) Note("Modul se nepodařilo spustit – podrobnosti najdeš v logu.", NoteKind.ERR,
            action = if (s?.can(Perm.LOGS) == true) ({ TextButton(onClick = { LocalNavHolder.nav("logs") }) { Text("Logy") } }) else null)
    }
    confirm.Dialog()
}

/** Banner „Tato funkce vyžaduje běžící modul“ (`needRunning()` ve WebUI). */
@Composable
fun NeedRunning(name: String, s: Status?, actions: Actions, what: String = "Tato funkce") {
    if (s == null || s.running(name)) return
    val g = LocalGraph.current
    Note("$what vyžaduje běžící modul ${Pages.moduleTitle(name)}.", NoteKind.WARN,
        action = if (s.can("modules:$name")) ({ TextButton(onClick = { actions.run("mod:$name", "Spuštěno") { g.api.module("start", name) } }) { Text("Spustit") } }) else null)
}

/** Navigace mimo composable kontext (z lambdy v Note). */
object LocalNavHolder { var nav: (String) -> Unit = {} }

@Composable
fun PageColumn(content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }

@Composable
fun Title(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
