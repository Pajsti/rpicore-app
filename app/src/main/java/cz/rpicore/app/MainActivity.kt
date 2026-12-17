package cz.rpicore.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.ui.AppRoot
import cz.rpicore.app.ui.theme.RpicoreTheme

class MainActivity : ComponentActivity() {
    /** Cílová obrazovka z oznámení / deep linku (NOTIFICATIONS §7). */
    private var pendingRoute by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pendingRoute = intent?.getStringExtra(EXTRA_ROUTE)
        val g = RpicoreApp.graph
        setContent {
            val s by g.settings.flow.collectAsStateWithLifecycle()
            val lang = cz.rpicore.app.core.i18n.I18n.resolve(s.language)
            cz.rpicore.app.core.i18n.I18n.lang = lang
            androidx.compose.runtime.key(lang) {
                RpicoreTheme(s.themeMode, s.dynamicColor) {
                    AppRoot(g, pendingRoute) { pendingRoute = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_ROUTE)?.let { pendingRoute = it }
    }

    companion object { const val EXTRA_ROUTE = "route" }
}
