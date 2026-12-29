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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.rpicore.app.AppGraph
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph chybí") }
val LocalSnackbar = staticCompositionLocalOf<SnackbarHostState> { error("Snackbar chybí") }
val LocalNav = staticCompositionLocalOf<(String) -> Unit> { {} }
/** Kolikrát někdo klepl na „Obnovit“ v horní liště: webové stránky (Pi-hole, WLED) se při změně načtou znovu. */
val LocalRefresh = compositionLocalOf { 0 }

/** Výsledek načtení dat obrazovky. */
class Loadable<T>(initial: T?) {
    var data by mutableStateOf(initial)
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(initial == null)
    internal var reloadKey by mutableStateOf(0)
    internal var refill = false

    /** Form fields are filled in from the data once for every version: `key(load.version) { … }`. */
    var version by mutableStateOf(0)
        internal set

    /** Loads the data again; when they are here, the form fields are filled in from them. */
    fun reload() { refill = true; reloadKey++ }

    /** Loads the data again and leaves the form fields as they are. */
    fun refresh() { reloadKey++ }

    /** Puts the form fields back to the data loaded last. */
    fun revert() { version++ }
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
                    if (state.refill) { state.refill = false; state.version++ }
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
 * A setting that is saved as soon as it is changed ([Actions.save]). [value] is what the screen shows; a slider changes
 * it while it is being dragged. It goes back to what the server has when the server doesn't take the change.
 */
class Saved<T>(initial: T) {
    var value by mutableStateOf(initial)
    internal var onServer = initial
}

/**
 * Spouštění akcí z UI: snackbar s výsledkem, „busy“ stav podle klíče (ochrana proti dvojkliku),
 * po `Timeout(sent=true)` hláška „Výsledek neznámý – ověřuji“ a obnovení stavu (ARCHITECTURE §5.4).
 * [scope] žije stejně dlouho jako aplikace: co člověk spustil, doběhne i po odchodu z obrazovky.
 */
class Actions(private val scope: CoroutineScope, private val snack: SnackbarHostState, private val refreshStatus: () -> Unit) {
    private val busy = mutableStateMapOf<Any, Boolean>()
    /** Newest values for [latest] that came while the previous one was on its way. */
    private val waiting = HashMap<Any, Any?>()
    fun isBusy(key: Any) = busy[key] == true

    /** [onFail] vrátí na obrazovce to, co se nepovedlo změnit. */
    fun run(key: Any, success: String? = null, refresh: Boolean = true, onDone: (suspend (Any?) -> Unit)? = null,
            onFail: (() -> Unit)? = null, block: suspend () -> Any?) {
        if (isBusy(key)) return
        busy[key] = true
        scope.launch {
            try {
                val r = block()
                success?.let { show(it) }
                onDone?.invoke(r)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                onFail?.invoke()
                show(e)
            } finally {
                busy.remove(key)
                if (refresh) refreshStatus()
            }
        }
    }

    /**
     * Like [run] for a value: one that comes while the previous one is on its way isn't lost, the newest is sent next.
     * [onDone] and [onFail] belong to the last one.
     */
    fun <T> latest(key: Any, value: T, success: String? = null, refresh: Boolean = false, onDone: (suspend (T) -> Unit)? = null,
                   onFail: (() -> Unit)? = null, block: suspend (T) -> Any?) {
        if (isBusy(key)) { waiting[key] = value; return }
        busy[key] = true
        scope.launch {
            var v = value
            try {
                while (true) {
                    val err = try {
                        block(v)
                        if (key !in waiting) onDone?.invoke(v)
                        null
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e }
                    if (key !in waiting) {
                        if (err != null) { onFail?.invoke(); show(err) } else success?.let { show(it) }
                        break
                    }
                    @Suppress("UNCHECKED_CAST")
                    v = waiting.remove(key) as T
                }
            } finally {
                waiting.remove(key)
                busy.remove(key)
                if (refresh) refreshStatus()
            }
        }
    }

    /** Saves [s] with the value [v]. When it can't be saved, the screen shows again what the server has. */
    fun <T> save(s: Saved<T>, v: T = s.value, refresh: Boolean = false, block: suspend (T) -> Any?) {
        s.value = v
        latest(s, v, "Uloženo", refresh, onFail = { s.value = s.onServer }) { block(it); s.onServer = it }
    }

    /** Tlačítka přehrávače: platí každé klepnutí, ohlásí se jen chyba. */
    fun tap(block: suspend () -> Unit) {
        scope.launch {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { show(e) }
        }
    }

    fun toast(msg: String) = show(msg)

    private fun show(e: Exception) = when {
        e is RpiError.Timeout && e.sent -> show("Výsledek neznámý – server neodpověděl, ověřuji stav…")
        e is RpiError.Timeout -> show(e.userMessage())
        else -> show(e.userMessage(), SnackbarDuration.Long)
    }

    /** showSnackbar čeká, až hláška zmizí (~4 s) – proto zvlášť, jinak by akce zůstala celou dobu „busy“ a další se zahodily. */
    private fun show(msg: String, duration: SnackbarDuration = SnackbarDuration.Short) {
        // Bez okna (aplikace je zavřená) by hláška čekala navždy.
        scope.launch { snack.currentSnackbarData?.dismiss(); withTimeoutOrNull(60_000) { snack.showSnackbar(msg, duration = duration) } }
    }
}

@Composable
fun rememberActions(): Actions {
    val scope = rememberAppScope()
    val snack = LocalSnackbar.current
    val g = LocalGraph.current
    return remember { Actions(scope, snack) { g.server.refreshSoon() } }
}

/** Hlavní vlákno jako `rememberCoroutineScope`, ale práce v něm odchodem z obrazovky neskončí. */
@Composable
fun rememberAppScope(): CoroutineScope {
    val g = LocalGraph.current
    return remember { CoroutineScope(g.scope.coroutineContext + AndroidUiDispatcher.Main) }
}

@Composable
fun OnDispose(block: () -> Unit) = DisposableEffect(Unit) { onDispose(block) }
