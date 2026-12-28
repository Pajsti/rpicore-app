package cz.rpicore.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.BuildConfig
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.core.data.ThemeMode
import cz.rpicore.app.core.data.VolumeTarget
import cz.rpicore.app.core.model.Modules
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.EventService
import cz.rpicore.app.service.events.NotificationPolicy
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.theme.LocalSemantic
import kotlinx.coroutines.launch

@Composable
private fun rememberUpdate(): ((AppSettings) -> AppSettings) -> Unit {
    val g = LocalGraph.current
    val scope = rememberCoroutineScope()
    return { t -> scope.launch { g.settings.update(t) } }
}

// ---------------------------------------------------------------- Nastavení (rozcestník)

@Composable
fun SettingsScreen() {
    val nav = LocalNav.current
    val g = LocalGraph.current
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    SectionCard {
        ListRow("Servery a připojení", ep.active?.let { "Aktivní: ${it.label}" } ?: "Offline", Icons.Default.Dns, onClick = { nav("settings/servers") })
        ListRow("Oznámení", if (st.notificationsEnabled) "Zapnuto" else "Vypnuto", Icons.Default.Notifications, onClick = { nav("settings/notifications") })
        ListRow("Vzhled a média", "Motiv, hlasitost tlačítky, ovládání v oznámení", Icons.Default.Palette, onClick = { nav("settings/appearance") })
        ListRow("Historie událostí", "Co appka zachytila a proč (ne)upozornila", Icons.Default.History, onClick = { nav("events") })
        ListRow("O aplikaci", "Verze ${BuildConfig.VERSION_NAME}", Icons.Default.Info, onClick = { nav("settings/about") })
    }
}

// ---------------------------------------------------------------- Oznámení

@Composable
fun NotificationSettingsScreen() {
    val g = LocalGraph.current
    val ctx = LocalContext.current
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val update = rememberUpdate()
    val snack = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    var unrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    OnResume { granted = ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED; unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName) }

    fun enable(on: Boolean) {
        update { it.copy(notificationsEnabled = on) }
        if (on) {
            if (st.eventServiceEnabled && !EventService.start(ctx)) scope.launch { snack.showSnackbar("Službu se teď nepodařilo spustit – zkusí se znovu za chvíli.") }
            EventService.schedule(ctx)
        } else { EventService.stop(ctx); EventService.unschedule(ctx) }
    }
    fun setService(on: Boolean) {
        update { it.copy(eventServiceEnabled = on) }
        if (on) scope.launch {
            kotlinx.coroutines.delay(300) // uložení nastavení, start() ho čte
            if (!EventService.start(ctx)) snack.showSnackbar("Službu se teď nepodařilo spustit – zkusí se znovu za chvíli.")
        } else EventService.stop(ctx)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (ok) enable(true) else scope.launch { snack.showSnackbar("Bez povolení oznámení nejde upozorňovat. Povol ho v nastavení systému.") }
    }

    SectionCard("Oznámení ze serveru", Icons.Default.Notifications) {
        ToggleRow("Upozorňovat na události", st.notificationsEnabled, { on ->
            if (on && !granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else enable(on)
        }, if (st.eventServiceEnabled) "Na pozadí běží služba s trvalým oznámením „RPIcore hlídá události“. Pi kontroluje každých ${st.pollIntervalSec} s."
           else "Bez trvalého oznámení – Pi se kontroluje zhruba každých 15 min.")
        if (st.notificationsEnabled) {
            ToggleRow("Okamžitá upozornění (trvalé oznámení)", st.eventServiceEnabled, { v -> setService(v) },
                "Android dovolí hlídat server nepřetržitě jen službě s trvalým oznámením. Vypnuto = oznámení zmizí, ale události chodí se zpožděním až 15 min a bez průběhu krmení a nahrávání.")
            if (st.eventServiceEnabled) Note("Oznámení můžeš i jen skrýt a služba poběží dál: vypni v systému kanál „Připojení k RPIcore“.", NoteKind.INFO, action = {
                TextButton(onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, cz.rpicore.app.service.events.Notifier.CH_SERVICE)) } }) { Text("Skrýt") } })
        }
        if (st.notificationsEnabled && !granted) Note("Oznámení jsou v systému zakázaná.", NoteKind.WARN, action = {
            TextButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)) }) { Text("Otevřít") } })
        if (st.notificationsEnabled && !unrestricted) Note("Spořič baterie může službu uspat a oznámení pak chodí se zpožděním.", NoteKind.INFO, action = {
            TextButton(onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))) } }) { Text("Povolit") } })
        Text("Interval kontroly: ${st.pollIntervalSec} s", style = MaterialTheme.typography.bodyMedium)
        Slider(st.pollIntervalSec.toFloat(), { v -> update { it.copy(pollIntervalSec = v.toInt()) } }, valueRange = 10f..120f, steps = 10)
        Text("Kratší = rychlejší upozornění, ale víc baterie a dotazů na Pi. Během krmení se kontroluje každé 2 s.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ToggleRow("Jen důležité", st.onlyImportant, { v -> update { it.copy(onlyImportant = v) } }, "Pohyb, chyby, výpadky, krmení – nic informativního.")
    }
    SectionCard("Kategorie", Icons.Default.Category) {
        Category.entries.forEach { c ->
            ToggleRow(c.title, NotificationPolicy.isEnabled(c, st), { on -> update { it.copy(disabledCategories = NotificationPolicy.setEnabled(c, it, on)) } }, c.desc)
        }
    }
    val status by g.server.status.collectAsStateWithLifecycle()
    val mods = status?.let { (it.available + it.modules.keys).toSet().sortedWith(Modules.byTitle) }.orEmpty()
    if (mods.isNotEmpty()) SectionCard("Moduly, které smí upozorňovat", Icons.Default.Notifications) {
        mods.forEach { m -> ToggleRow(Pages.moduleTitle(m), m !in st.mutedModules, { on -> update { it.copy(mutedModules = if (on) it.mutedModules - m else it.mutedModules + m) } }) }
    }
    var pick by remember { mutableStateOf<Boolean?>(null) } // true = od, false = do
    SectionCard("Tiché hodiny", Icons.Default.Bedtime) {
        ToggleRow("Tiché hodiny", st.quietHoursEnabled, { v -> update { it.copy(quietHoursEnabled = v) } }, "Méně důležitá oznámení se jen uloží do historie; pohyb v režimu Pryč a chyby projdou.")
        if (st.quietHoursEnabled) Buttons {
            OutlinedButton(onClick = { pick = true }) { Text("Od " + hm(st.quietFromMin)) }
            OutlinedButton(onClick = { pick = false }) { Text("Do " + hm(st.quietToMin)) }
        }
    }
    pick?.let { from -> TimePickDialog({ pick = null }) { t ->
        val (h, m) = t.split(":").map { it.toInt() }
        update { if (from) it.copy(quietFromMin = h * 60 + m) else it.copy(quietToMin = h * 60 + m) }; pick = null } }
    SectionCard("Omezení opakování", Icons.Default.Timer) {
        Text("Pohyb – nejvýš 1 oznámení za ${st.motionCooldownSec} s (další se sloučí)", style = MaterialTheme.typography.bodyMedium)
        Slider(st.motionCooldownSec.toFloat(), { v -> update { it.copy(motionCooldownSec = v.toInt()) } }, valueRange = 10f..600f, steps = 58)
        Text("Zátěž a chyby – stejné upozornění nejdřív po ${st.alertCooldownMin} min", style = MaterialTheme.typography.bodyMedium)
        Slider(st.alertCooldownMin.toFloat(), { v -> update { it.copy(alertCooldownMin = v.toInt()) } }, valueRange = 1f..120f)
    }
}

private fun hm(min: Int) = "%d:%02d".format(min / 60, min % 60)

@Composable
private fun OnResume(block: () -> Unit) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) block() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

// ---------------------------------------------------------------- Vzhled a média

@Composable
fun AppearanceScreen() {
    val g = LocalGraph.current
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val update = rememberUpdate()
    SectionCard("Jazyk / Language", Icons.Default.Language) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("system" to "Podle systému", "cs" to "Čeština", "en" to "English").forEachIndexed { i, (v, l) ->
                SegmentedButton(st.language == v, { update { it.copy(language = v) } }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(l) }
            }
        }
    }
    SectionCard("Motiv", Icons.Default.Palette) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(ThemeMode.SYSTEM to "Podle systému", ThemeMode.LIGHT to "Světlý", ThemeMode.DARK to "Tmavý").forEachIndexed { i, (m, l) ->
                SegmentedButton(st.themeMode == m, { update { it.copy(themeMode = m) } }, SegmentedButtonDefaults.itemShape(i, 3), icon = {}) { Text(l) }
            }
        }
        ToggleRow("Barvy podle tapety (Material You)", st.dynamicColor, { v -> update { it.copy(dynamicColor = v) } }, "Vypnuto = barvy webového panelu rpicore.")
    }
    SectionCard("Ovládání hudby z telefonu", Icons.Default.MusicNote) {
        ToggleRow("Přehrávač v oznámení a na zamčené obrazovce", st.mediaSessionEnabled, { v -> update { it.copy(mediaSessionEnabled = v) } },
            "Když na Pi hraje hudba, ovládáš ji z oznámení, z hodinek, Bluetooth sluchátek a tlačítky hlasitosti.")
        if (st.mediaSessionEnabled) {
            ToggleRow("Zobrazovat i při Spotify Connect", st.mediaSessionSpotify, { v -> update { it.copy(mediaSessionSpotify = v) } },
                "Zapnuto = se Spotify Soloist ovládáš Spotify i z oznámení RPIcore. Vypnuto = když na Pi hraje Spotify, přehrávač RPIcore se v oznámení nezobrazí a nepřekáží ovládání v aplikaci Spotify.")
            Text("Krok hlasitosti tlačítky: ${st.volumeStep} %", style = MaterialTheme.typography.bodyMedium)
            Slider(st.volumeStep.toFloat(), { v -> update { it.copy(volumeStep = v.toInt()) } }, valueRange = 1f..10f, steps = 8)
            Choice("Tlačítka hlasitosti ovládají", listOf(VolumeTarget.AUTO to "Automaticky (BT reproduktor, je-li připojen)", VolumeTarget.PLAYER to "Přehrávač na Pi (MPD)",
                VolumeTarget.BT_SPEAKER to "Bluetooth reproduktor"), st.volumeTarget) { t -> update { it.copy(volumeTarget = t) } }
            Text("Po pozastavení nechat přehrávač v oznámení ${st.mediaGraceMin} min", style = MaterialTheme.typography.bodyMedium)
            Slider(st.mediaGraceMin.toFloat(), { v -> update { it.copy(mediaGraceMin = v.toInt()) } }, valueRange = 1f..60f)
            Note("Tlačítka hlasitosti mění hlasitost na Pi jen ve chvíli, kdy je rpicore přehrávač aktivní (hraje nebo je pozastavený). Spotify se ovládá v aplikaci Spotify.")
        }
    }
}

// ---------------------------------------------------------------- O aplikaci

@Composable
fun AboutScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val sem = LocalSemantic.current
    SectionCard("rpicore pro Android", Icons.Default.Info) {
        KeyValue("Verze", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        KeyValue("Server", raw(s?.host?.hostname).ifEmpty { "—" })
        KeyValue("Moduly na serveru", s?.let { "${it.modules.size} načtených / ${it.available.size} dostupných" } ?: "—")
    }
    SectionCard("Volitelné funkce serveru", Icons.Default.Extension) {
        val cover = g.media.coverSupported
        ListRow("Obaly alb z MPD", when (cover) { true -> "podporováno"; false -> "server nepodporuje – zobrazuje se ikona"; null -> "neověřeno" }, Icons.Default.Album,
            iconTint = if (cover == true) sem.ok else sem.muted)
        val push by EventService.push.collectAsStateWithLifecycle()
        ListRow("Okamžité události", when (push) {
            true -> "podporováno – server je posílá hned"
            false -> "Bez rozšíření serveru appka zjišťuje změny dotazováním stavu."
            null -> "neověřeno – okamžitá upozornění jsou vypnutá nebo server neodpovídá"
        }, Icons.Default.Bolt, iconTint = if (push == true) sem.ok else sem.muted)
        Note("Obojí umí doplnit rozšíření serveru rpicore; aplikace ho pozná sama.")
    }
    SectionCard("Soukromí", Icons.Default.Lock) {
        Text("Heslo a přihlašovací cookie jsou uložené šifrovaně v Android Keystore a nezálohují se. Appka komunikuje jen s tvým serverem (lokálně nebo přes Tailscale) – žádná analytika ani cloud.",
            style = MaterialTheme.typography.bodyMedium)
    }
}

// ---------------------------------------------------------------- Historie událostí

@Composable
fun EventsScreen() {
    val g = LocalGraph.current
    val events by g.eventStore.events.collectAsStateWithLifecycle()
    val st by g.settings.flow.collectAsStateWithLifecycle()
    val confirm = rememberConfirm()
    val sem = LocalSemantic.current
    val nav = LocalNav.current
    val df = I18n.dayFormat(after = " H:mm:ss")
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!st.notificationsEnabled) Note("Oznámení jsou vypnutá – události se zaznamenávají jen když běží sledování.", NoteKind.INFO,
            action = { TextButton(onClick = { nav("settings/notifications") }) { Text("Zapnout") } })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(plural(events.size, "událost", "události", "událostí"), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            if (events.isNotEmpty()) TextButton(onClick = { confirm.ask("Vymazat historii událostí?") { g.eventStore.clear() } }) { Text("Vymazat") }
        }
        if (events.isEmpty()) Empty("Zatím žádné události.")
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(events.sortedByDescending { it.tsMs }, key = { it.key + it.tsMs }) { e ->
                val cat = Category.byId(e.category)
                ListRow(e.title, listOfNotNull(java.time.Instant.ofEpochMilli(e.tsMs).atZone(cz.rpicore.app.core.model.PiTime.zone).format(df), e.text.takeIf { it.isNotBlank() },
                    if (!e.shown) "neoznámeno" + (e.reason?.let { " ($it)" } ?: "") else null).joinToString(" · "),
                    when (cat) { Category.MOTION, Category.CLIP, Category.CAMERA_MODE -> Icons.Default.Videocam; Category.FEEDER -> cz.rpicore.app.ui.components.RpIcons.Fish
                        Category.MODULE_ERROR, Category.LOAD -> Icons.Default.Warning; Category.SERVER, Category.ENDPOINT -> Icons.Default.Dns; else -> Icons.Default.Notifications },
                    iconTint = if (e.important) sem.warn else if (e.shown) MaterialTheme.colorScheme.primary else sem.muted)
            }
        }
    }
    confirm.Dialog()
}
