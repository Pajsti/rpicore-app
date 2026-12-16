package cz.rpicore.app.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.rpicore.app.AppGraph
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph chybí") }
val LocalSnackbar = staticCompositionLocalOf<SnackbarHostState> { error("Snackbar chybí") }
val LocalNav = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Výsledek načtení dat obrazovky. */
class Loadable<T>(initial: T?) {
    var data by mutableStateOf(initial)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(initial == null)
    var reloadKey by mutableStateOf(0)
    fun reload() { reloadKey++ }
}

/**
 * Načte data při zobrazení a při [Loadable.reload]. Pokud je [pollMs] > 0, opakuje jen když je obrazovka
 * viditelná (STARTED) – jako WebUI `document.hidden`.
 */
@Composable
fun <T> rememberLoad(vararg keys: Any?, pollMs: Long = 0, enabled: Boolean = true, load: suspend () -> T): Loadable<T> {
    val state = remember(*keys) { Loadable<T>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, state.reloadKey, enabled) {
        if (!enabled) { state.loading = false; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    state.data = load(); state.error = null
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { state.error = e.userMessage() }
                state.loading = false
                if (pollMs <= 0) break
                delay(pollMs)
            }
        }
    }
    return state
}

/** Lease na polling `/api/status` po dobu, kdy je obrazovka viditelná. */
@Composable
fun StatusLease(intervalMs: Long = 4_000) {
    val g = LocalGraph.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(intervalMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val lease = g.server.lease(intervalMs)
            try { kotlinx.coroutines.awaitCancellation() } finally { lease.close() }
        }
    }
}

/**
 * Spouštění akcí z UI: snackbar s výsledkem, „busy“ stav podle klíče (ochrana proti dvojkliku),
 * po `Timeout(sent=true)` hláška „Výsledek neznámý – ověřuji“ a obnovení stavu (ARCHITECTURE §5.4).
 */
class Actions(private val scope: CoroutineScope, private val snack: SnackbarHostState, private val g: AppGraph) {
    val busy = mutableStateMapOf<String, Boolean>()
    fun isBusy(key: String) = busy[key] == true

    fun run(key: String, success: String? = null, refresh: Boolean = true, onDone: (suspend (Any?) -> Unit)? = null, block: suspend () -> Any?) {
        if (isBusy(key)) return
        busy[key] = true
        scope.launch {
            try {
                val r = block()
                success?.let { snack.showSnackbar(it, duration = SnackbarDuration.Short) }
                onDone?.invoke(r)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: RpiError.Timeout) {
                if (e.sent) { snack.showSnackbar("Výsledek neznámý – server neodpověděl, ověřuji stav…") } else snack.showSnackbar(e.userMessage())
            } catch (e: Exception) {
                snack.showSnackbar(e.userMessage(), duration = SnackbarDuration.Long)
            } finally {
                busy.remove(key)
                if (refresh) g.server.refreshSoon()
            }
        }
    }

    fun toast(msg: String) { scope.launch { snack.showSnackbar(msg) } }
}

@Composable
fun rememberActions(): Actions {
    val scope = rememberCoroutineScope()
    val snack = LocalSnackbar.current
    val g = LocalGraph.current
    return remember { Actions(scope, snack, g) }
}

@Composable
fun OnDispose(block: () -> Unit) = DisposableEffect(Unit) { onDispose(block) }
