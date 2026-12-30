package cz.rpicore.app.ui

import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuite
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldLayout
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScope
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import cz.rpicore.app.AppGraph
import cz.rpicore.app.core.data.ConnState
import cz.rpicore.app.core.net.EndpointId
import cz.rpicore.app.ui.components.Dot
import cz.rpicore.app.ui.guard.LocalRights
import cz.rpicore.app.ui.screens.*
import cz.rpicore.app.ui.theme.LocalSemantic

private val bottom = listOf(Pages.overview, Pages.feeder, Pages.camera, Pages.media)

@Composable
fun AppRoot(g: AppGraph, nav: NavHostController, pendingRoute: String?, onRouteConsumed: () -> Unit) {
    val settings by g.settings.flow.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    CompositionLocalProvider(LocalGraph provides g, LocalSnackbar provides snack) {
        if (!settings.onboarded) {
            LaunchedEffect(Unit) { runCatching { nav.popBackStack("overview", false) } }   // after signing in the app starts from the overview
            Box(Modifier.fillMaxSize().aboveKeyboard()) { OnboardingScreen() }
            return@CompositionLocalProvider
        }
        LocalNavHolder.nav = { r -> nav.navigate(r) { launchSingleTop = true } }
        LaunchedEffect(pendingRoute) {
            pendingRoute?.let { r0 ->
                // „camera@<ms>“ = otevřít Kameru a na časové ose skočit na záznam z dané chvíle
                val r = if (r0.startsWith("camera@")) { cz.rpicore.app.ui.screens.CameraFocus.atMs = r0.substringAfter('@').toLongOrNull(); "camera" } else r0
                runCatching { nav.navigate(r) { launchSingleTop = true } }; onRouteConsumed()
            }
        }
        CompositionLocalProvider(LocalNav provides LocalNavHolder.nav) { Shell(g, nav, snack) }
    }
}

/**
 * Obsah končí nad klávesnicí, jinak by zakryla pole, do kterého se píše (okno se samo nezmenší). Spodní lišta zůstává
 * schovaná za klávesnicí, proto se počítá jen to, co klávesnice zakryje z obsahu.
 */
@Composable
private fun Modifier.aboveKeyboard(): Modifier {
    val ime = WindowInsets.ime
    val window = LocalView.current.rootView
    var below by remember { mutableIntStateOf(0) }
    return onGloballyPositioned { below = (window.height - it.boundsInWindow().bottom.toInt()).coerceAtLeast(0) }.layout { content, c ->
        val covered = (ime.getBottom(this) - below).coerceIn(0, c.maxHeight)
        val p = content.measure(c.copy(minHeight = (c.minHeight - covered).coerceAtLeast(0), maxHeight = c.maxHeight - covered))
        layout(p.width, p.height + covered) { p.place(0, 0) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Shell(g: AppGraph, nav: NavHostController, snack: SnackbarHostState) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "overview"
    val status by g.server.status.collectAsStateWithLifecycle()
    val topLevel = route in bottom.map { it.route } || route == "more"
    // Telefon na šířku: lišty nahoře a dole by vzaly polovinu výšky. Nabídka je proto vlevo a horní lišta nižší.
    val cfg = LocalConfiguration.current
    val wide = cfg.screenHeightDp < 480 && cfg.screenWidthDp >= 560
    // S klávesnicí by na obsah zbyly dva řádky, horní lišta počká.
    val tight = WindowInsets.isImeVisible && cfg.screenHeightDp < 480

    Menu(if (wide) NavigationSuiteType.NavigationRail else NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfo()), {
        (bottom + PageInfo("more", "Více", Icons.Default.GridView)).filter { Pages.visible(it, status) }.forEach { p ->
            item(
                selected = route == p.route || (p.route == "more" && !topLevel),
                // Bez saveState/restoreState: stránka otevřená „nad“ záložkou (Historie z oznámení, WLED…) se jinak
                // uložila do zásobníku té záložky a klepnutí na Kameru pak otevíralo Historii.
                onClick = { nav.navigate(p.route) { popUpTo("overview"); launchSingleTop = true } },
                icon = { Icon(p.icon, null) },
                label = { Text(p.title) },
            )
        }
    }) {
        val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
        var refreshes by remember { mutableIntStateOf(0) }
        // Nová obrazovka začíná nahoře → horní lištu vždy znovu ukázat (jinak zůstane sbalená z minulé).
        androidx.compose.runtime.LaunchedEffect(route) { scroll.state.heightOffset = 0f; scroll.state.contentOffset = 0f }
        Scaffold(
            modifier = Modifier.aboveKeyboard().nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                if (!tight) TopAppBar(
                    title = { Text(titleFor(route, entry?.arguments?.getString("name")), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { if (!topLevel) IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") } },
                    actions = {
                        // Podstránka: místo patří názvu, takže bez žárovky a stav spojení jen jako tečka.
                        if (topLevel && g.settings.current.wledUrl.isNotBlank())
                            IconButton(onClick = { nav.navigate("wled") { launchSingleTop = true } }) { Icon(Icons.Default.Lightbulb, "LED pásek (WLED)") }
                        EndpointChip(g, compact = !topLevel) { nav.navigate("settings/servers") { launchSingleTop = true } }
                        IconButton(onClick = { refreshes++; g.endpoints.recheckNow(); g.server.refreshSoon() }) { Icon(Icons.Default.Refresh, "Obnovit") }
                    },
                    expandedHeight = if (wide) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                    scrollBehavior = scroll,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = if (wide) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer),
                )
            },
            snackbarHost = { cz.rpicore.app.ui.i18n.TrSnackbarHost(snack) },
            containerColor = MaterialTheme.colorScheme.background,
        ) { pad ->
            val dir = LocalLayoutDirection.current
            CompositionLocalProvider(LocalRefresh provides refreshes, LocalRights provides status?.perms,
                LocalBelow provides if (WindowInsets.isImeVisible) 0.dp else pad.calculateBottomPadding()) {
            NavHost(nav, startDestination = "overview", Modifier.padding(pad.calculateStartPadding(dir), pad.calculateTopPadding(), pad.calculateEndPadding(dir))) {
                page("overview") { OverviewScreen() }
                page("feeder") { FeederScreen() }
                page("camera") { CameraScreen() }
                page("media") { MediaScreen() }
                page("more") { MoreScreen() }
                page("smarthome") { SmartHomeScreen() }
                page("automation") { AutomationScreen() }
                page("googlecast") { CastScreen() }
                page("network") { NetworkScreen() }
                fullPage("wled") { WledScreen() }
                fullPage("pihole") { PiholeScreen() }
                page("storage") { StorageScreen() }
                page("tunnel") { TunnelScreen() }
                page("tailscale") { TailscaleScreen() }
                page("utility") { UtilityScreen() }
                page("dev") { DevScreen() }
                fullPage("logs") { LogsScreen() }
                fullPage("terminal") { TerminalScreen() }
                page("system") { SystemScreen() }
                page("acl") { AclScreen() }
                fullPage("events") { EventsScreen() }
                page("settings") { SettingsScreen() }
                page("settings/servers") { ServersScreen() }
                page("settings/notifications") { NotificationSettingsScreen() }
                page("settings/appearance") { AppearanceScreen() }
                page("settings/about") { AboutScreen() }
                page("module/{name}") { e -> GenericModuleScreen(e.arguments?.getString("name").orEmpty()) }
            }
            }
        }
    }
}

/** Jako NavigationSuiteScaffold, jen nabídka po straně se dá posouvat: na malém displeji s velkým písmem se celá nevejde. */
@Composable
private fun Menu(type: NavigationSuiteType, items: NavigationSuiteScope.() -> Unit, content: @Composable () -> Unit) {
    val side = type == NavigationSuiteType.NavigationRail
    Surface(color = NavigationSuiteScaffoldDefaults.containerColor, contentColor = NavigationSuiteScaffoldDefaults.contentColor) {
        val insets = if (side) NavigationRailDefaults.windowInsets else NavigationBarDefaults.windowInsets
        val fit = if (side) Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Top)).verticalScroll(rememberScrollState()) else Modifier
        NavigationSuiteScaffoldLayout({ NavigationSuite(fit, type, content = items) }, type) {
            Box(Modifier.consumeWindowInsets(insets.only(if (side) WindowInsetsSides.Start else WindowInsetsSides.Bottom))) { content() }
        }
    }
}

/** Systémová lišta pod obsahem, když dole není nabídka. Stránky jsou vidět i pod ní, jen jejich konec zůstane nad ní. */
private val LocalBelow = compositionLocalOf { 0.dp }

/** Stránka, která vyplní okno a posouvá se sama (web, logy, terminál). */
private fun androidx.navigation.NavGraphBuilder.fullPage(route: String, content: @Composable () -> Unit) =
    composable(route) { Box(Modifier.fillMaxSize().padding(bottom = LocalBelow.current)) { content() } }

/** Stránka se scrollováním, okraji a omezenou šířkou (čitelnost na tabletu/DeX). */
private fun androidx.navigation.NavGraphBuilder.page(route: String, content: @Composable (androidx.navigation.NavBackStackEntry) -> Unit) =
    composable(route) { e ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                // na celou výšku, ať jde schovaná horní lišta stáhnout zpět i na krátké stránce
                Modifier.widthIn(max = 900.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ConnectionBanner()
                content(e)
                Spacer(Modifier.height(24.dp + LocalBelow.current))
            }
        }
    }

private fun titleFor(route: String, name: String?): String = when {
    route == "more" -> "Více"
    route == "module/{name}" -> Pages.moduleTitle(name.orEmpty())
    route == "settings/servers" -> "Servery"
    route == "settings/notifications" -> "Oznámení"
    route == "settings/appearance" -> "Vzhled a média"
    route == "settings/about" -> "O aplikaci"
    else -> Pages.all.firstOrNull { it.route == route }?.title ?: "RPIcore"
}

/** Čip „Lokální / Tailscale / Offline“ + latence (IMPLEMENTATION_PLAN E4). */
@Composable
fun EndpointChip(g: AppGraph, compact: Boolean = false, onClick: () -> Unit) {
    val ep by g.endpoints.state.collectAsStateWithLifecycle()
    val conn by g.server.conn.collectAsStateWithLifecycle()
    val sem = LocalSemantic.current
    val active = ep.active
    val offline = active == null || conn is ConnState.Offline
    val label = when {
        active == null -> if (ep.checking) "Hledám…" else "Offline"
        else -> active.label + (ep.health(active).latencyMs?.let { " · ${it} ms" } ?: "")
    }
    if (compact && !offline) {
        IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = cz.rpicore.app.ui.i18n.tr("Připojení: $label") }) {
            Dot(if (active == EndpointId.LOCAL) sem.ok else sem.info, 10)
        }
        return
    }
    AssistChip(
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        leadingIcon = { Dot(if (offline) sem.err else if (active == EndpointId.LOCAL) sem.ok else sem.info) },
        colors = AssistChipDefaults.assistChipColors(),
        modifier = Modifier.padding(end = 4.dp),
    )
}

/** Výpadek serveru: srozumitelná hláška a automatické obnovení (jako `waitBack` ve WebUI). */
@Composable
fun ConnectionBanner() {
    val g = LocalGraph.current
    val conn by g.server.conn.collectAsStateWithLifecycle()
    val c = conn
    if (c is ConnState.Offline) {
        val nav = LocalNav.current
        cz.rpicore.app.ui.components.Note(
            when { c.auth -> "Přihlášení: ${c.message}"
                c.message == "Server neodpovídá" -> "Server neodpovídá. Zkouším znovu…"
                else -> "Server neodpovídá – ${c.message}. Zkouším znovu…" },
            cz.rpicore.app.ui.components.NoteKind.ERR,
            action = { androidx.compose.material3.TextButton(onClick = { if (c.auth) nav("settings/servers") else { g.endpoints.recheckNow(); g.server.refreshSoon() } }) {
                Text(if (c.auth) "Přihlásit" else "Znovu") } },
        )
    }
}

@Composable
fun RowSpacer() = Spacer(Modifier.width(8.dp))

@Composable
fun Centered(content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { content() }
