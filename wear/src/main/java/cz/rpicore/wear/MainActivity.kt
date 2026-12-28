package cz.rpicore.wear

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.dynamicColorScheme
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import cz.rpicore.wear.ui.CameraScreen
import cz.rpicore.wear.ui.ClimateScreen
import cz.rpicore.wear.ui.FeederScreen
import cz.rpicore.wear.ui.HomeScreen
import cz.rpicore.wear.ui.LibraryScreen
import cz.rpicore.wear.ui.LocalGraph
import cz.rpicore.wear.ui.LogsScreen
import cz.rpicore.wear.ui.MediaScreen
import cz.rpicore.wear.ui.ModulesScreen
import cz.rpicore.wear.ui.RadioScreen
import cz.rpicore.wear.ui.SettingsScreen
import cz.rpicore.wear.ui.SystemScreen
import cz.rpicore.wear.ui.WledScreen

class MainActivity : ComponentActivity() {
    /** Obrazovka, kterou chce otevřít dlaždice/komplikace (i když appka už běží). */
    private val pending = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pending.value = screen(intent)
        setContent {
            val s = WatchApp.graph.settings.flow.collectAsState().value
            val lang = cz.rpicore.app.core.i18n.I18n.resolve(s.language)
            cz.rpicore.app.core.i18n.I18n.lang = lang
            androidx.compose.runtime.key(lang) { WatchRoot(pending.value) { pending.value = null } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pending.value = screen(intent)
    }

    /** Okno smí otevřít i jiná aplikace; s neznámým názvem se ukáže úvodní stránka. */
    private fun screen(i: Intent?) = runCatching { i?.getStringExtra(EXTRA_SCREEN) }.getOrNull()?.takeIf { it in SCREENS }

    companion object {
        const val EXTRA_SCREEN = "screen"
        /** Co otevírají dlaždice a komplikace. */
        val SCREENS = setOf("home", "climate", "feeder", "media", "wled")
    }
}

@Composable
fun WatchRoot(pending: String?, consumed: () -> Unit) {
    val ctx = LocalContext.current
    MaterialTheme(colorScheme = dynamicColorScheme(ctx) ?: ColorScheme()) {
        CompositionLocalProvider(LocalGraph provides WatchApp.graph) {
            AppScaffold(timeText = { TimeText() }) {
                val nav = rememberSwipeDismissableNavController()
                val go: (String) -> Unit = { nav.navigate(it) }
                LaunchedEffect(pending) {
                    if (pending != null) { nav.navigate(pending) { popUpTo("home") }; consumed() }
                }
                SwipeDismissableNavHost(navController = nav, startDestination = "home") {
                    composable("home") { HomeScreen(go) }
                    composable("system") { SystemScreen(go) }
                    composable("feeder") { FeederScreen() }
                    composable("camera") { CameraScreen(go) }
                    composable("camlive") { cz.rpicore.wear.ui.CamFullScreen() }
                    composable("motion") { cz.rpicore.wear.ui.MotionScreen(go) }
                    composable("clip") { cz.rpicore.wear.ui.ClipScreen() }
                    composable("media") { MediaScreen(go) }
                    composable("library") { LibraryScreen() }
                    composable("radio") { RadioScreen() }
                    composable("climate") { ClimateScreen() }
                    composable("wled") { WledScreen() }
                    composable("modules") { ModulesScreen() }
                    composable("logs") { LogsScreen() }
                    composable("network") { cz.rpicore.wear.ui.NetworkScreen() }
                    composable("usb") { cz.rpicore.wear.ui.UsbScreen() }
                    composable("settings") { SettingsScreen() }
                }
            }
        }
    }
}
