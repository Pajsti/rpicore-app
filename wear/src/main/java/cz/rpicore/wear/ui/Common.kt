package cz.rpicore.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.FailureConfirmationDialog
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SuccessConfirmationDialog
import cz.rpicore.wear.ui.i18n.Text
import androidx.wear.compose.material3.confirmationDialogCurvedText
import cz.rpicore.app.core.net.userMessage
import cz.rpicore.wear.WatchGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

val LocalGraph = staticCompositionLocalOf<WatchGraph> { error("graph") }

/** Obrazovka se seznamem (otočná luneta scrolluje, čas nahoře, indikátor posunu). */
@Composable
fun ListScreen(content: ScalingLazyListScope.() -> Unit) {
    val st = rememberScalingLazyListState()
    ScreenScaffold(scrollState = st) { pad ->
        ScalingLazyColumn(state = st, contentPadding = pad, modifier = Modifier.fillMaxSize(), content = content)
    }
}

/** Polling `/api/status`, jen když je obrazovka vidět (šetří baterii hodinek i Pi). */
@Composable
fun PollStatus(intervalMs: Long = 5_000) {
    val g = LocalGraph.current
    LifecycleResumeEffect(intervalMs) {
        val lease = g.server.lease(intervalMs)
        onPauseOrDispose { lease.close() }
    }
}

@Stable
class Load<T>(val data: T?, val error: String?, val loading: Boolean, val reload: () -> Unit)

/** Jednoduché načtení dat s ručním obnovením. */
@Composable
fun <T> rememberLoad(vararg keys: Any?, block: suspend () -> T): Load<T> {
    var data by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(*keys, tick) {
        loading = true
        try { data = block(); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.userMessage() }
        loading = false
    }
    return Load(data, error, loading) { tick++ }
}

/** Provádění akcí s potvrzením výsledku (zelená fajfka / červený křížek přes celé hodinky). */
@Stable
class Actions(private val scope: kotlinx.coroutines.CoroutineScope, private val result: MutableState<Pair<Boolean, String>?>, private val busy: MutableState<Set<String>>) {
    /** Nejnovější hodnoty pro [latest], které přišly, než se odeslala předchozí. */
    private val waiting = HashMap<String, Any?>()
    fun isBusy(key: String) = key in busy.value

    /**
     * Jako [run] pro hodnotu (jas, barva), která se mění rychleji, než se stačí odesílat: co přijde mezitím, se
     * neztratí, pošle se pak ta nejnovější. [onDone] a [onFail] patří k poslední.
     */
    fun <T> latest(key: String, value: T, onDone: () -> Unit = {}, onFail: () -> Unit = {}, block: suspend (T) -> Unit) {
        if (isBusy(key)) { waiting[key] = value; return }
        busy.value += key
        scope.launch {
            var v = value
            try {
                while (true) {
                    val err = try { block(v); null } catch (e: CancellationException) { throw e } catch (e: Exception) { e }
                    if (key !in waiting) {
                        if (err == null) onDone() else { onFail(); result.value = false to err.userMessage() }
                        break
                    }
                    @Suppress("UNCHECKED_CAST")
                    v = waiting.remove(key) as T
                }
            } finally { waiting.remove(key); busy.value -= key }
        }
    }

    fun run(key: String, ok: String? = null, onDone: suspend () -> Unit = {}, block: suspend () -> Unit) {
        if (isBusy(key)) return
        busy.value += key
        scope.launch {
            try {
                block()
                if (ok != null) result.value = true to ok
                onDone()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                result.value = false to e.userMessage()
            } finally { busy.value -= key }
        }
    }
    fun fail(msg: String) { result.value = false to msg }
}

@Composable
fun rememberActions(): Actions {
    val scope = rememberCoroutineScope()
    val result = remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val busy = remember { mutableStateOf(emptySet<String>()) }
    val r = result.value
    val style = ConfirmationDialogDefaults.curvedTextStyle
    if (r?.first == true) SuccessConfirmationDialog(visible = true, onDismissRequest = { result.value = null },
        curvedText = { confirmationDialogCurvedText(r.second.take(28), style) })
    if (r?.first == false) {
        // Chybová hláška bývá delší než se vejde do oblouku → běžný dialog s textem.
        AlertDialog(visible = true, onDismissRequest = { result.value = null }, title = { Text("Chyba", textAlign = TextAlign.Center) },
            text = { Text(r.second, textAlign = TextAlign.Center) },
            edgeButton = { AlertDialogDefaults.EdgeButton(onClick = { result.value = null }) { Text("OK") } })
    }
    return remember { Actions(scope, result, busy) }
}

/** Potvrzovací dialog pro nevratné akce (krmení, restart). */
@Composable
fun ConfirmDialog(visible: Boolean, title: String, text: String? = null, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(visible = visible, onDismissRequest = onDismiss, title = { Text(title, textAlign = TextAlign.Center) },
        text = text?.let { { Text(it, textAlign = TextAlign.Center) } },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = { onDismiss(); onConfirm() }) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) })
}

@Composable
fun Header(text: String) = ListHeader { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }

@Composable
fun NavButton(label: String, icon: ImageVector, secondary: String? = null, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        icon = { Icon(icon, null) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) })
}

@Composable
fun ActionButton(label: String, icon: ImageVector, enabled: Boolean = true, primary: Boolean = false, secondary: String? = null, onClick: () -> Unit) {
    val colors = if (primary) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth(), enabled = enabled, colors = colors,
        icon = { Icon(icon, null) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) })
}

/** Dvojice „popisek – hodnota“ na jednom řádku. */
@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))

@Composable
fun ErrorBox(msg: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(msg, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 12.dp))
        FilledTonalButton(onClick = onRetry, icon = { Icon(Icons.Default.Refresh, null) }, label = { Text("Znovu") })
    }
}

@Composable
fun Spinner() = Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(32.dp)) }

@Composable
fun Centered(content: @Composable BoxScope.() -> Unit) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center, content = content)

fun fmt1(v: Double?) = v?.let { String.format(cz.rpicore.app.core.i18n.I18n.locale, "%.1f", it) } ?: "–"
fun fmt0(v: Double?) = v?.let { Math.round(it).toString() } ?: "–"

fun uptime(s: Long): String {
    val d = s / 86400; val h = (s % 86400) / 3600; val m = (s % 3600) / 60
    return if (d > 0) "${d} d ${h} h" else if (h > 0) "${h} h ${m} min" else "${m} min"
}

fun mmss(sec: Double): String { val s = sec.toLong(); return "%d:%02d".format(s / 60, s % 60) }

private val HM = java.time.format.DateTimeFormatter.ofPattern("H:mm")
private val DHM = java.time.format.DateTimeFormatter.ofPattern("d. M. H:mm")

/** ISO čas serveru → „dnes 8:00“ / „zítra 8:00“ / „3. 12. 8:00“. */
fun fmtWhen(iso: String?): String {
    if (iso.isNullOrBlank()) return "–"
    val t = runCatching { java.time.LocalDateTime.parse(iso.take(19).replace(' ', 'T')) }.getOrNull() ?: return iso
    val today = cz.rpicore.app.core.model.PiTime.today()
    return when (t.toLocalDate()) {
        today -> "dnes " + t.format(HM)
        today.plusDays(1) -> "zítra " + t.format(HM)
        today.minusDays(1) -> "včera " + t.format(HM)
        else -> t.format(DHM)
    }
}
