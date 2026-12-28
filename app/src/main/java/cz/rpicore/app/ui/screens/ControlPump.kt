package cz.rpicore.app.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cz.rpicore.app.core.net.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Posílá změny obrazu kamery (expozice, jas…) i během tažení posuvníku. Běží vždy jen jeden požadavek
 * a čekající změny se slučují na poslední hodnoty, takže se na pomalé lince nic nehromadí ani nezahodí.
 * Volat jen z hlavního vlákna.
 */
class ControlPump(
    private val scope: CoroutineScope,
    /** (hodnoty, uložit) → názvy prvků, které kamera nepřijala */
    private val send: suspend (Map<String, Any?>, Boolean) -> Set<String>,
    private val onMessage: (String) -> Unit,
) {
    private var busy = false
    private var values = emptyMap<String, Any?>()
    private var save = false
    private var done = emptyList<(Boolean) -> Unit>()

    /** [onDone] se dozví, jestli požadavek prošel. */
    fun push(v: Map<String, Any?>, save: Boolean, onDone: ((Boolean) -> Unit)? = null) {
        values = values + v
        this.save = this.save || save
        onDone?.let { done = done + it }
        if (!busy) { busy = true; scope.launch { drain() } }
    }

    private suspend fun drain() {
        try {
            while (values.isNotEmpty()) {
                val v = values; val s = save; val d = done
                values = emptyMap(); save = false; done = emptyList()
                val ok = try {
                    val errs = send(v, s)
                    if (s) onMessage(if (errs.isEmpty()) "Nastaveno" else "Kamera nepřijala: " + errs.joinToString { CONTROLS[it] ?: it })
                    true
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { if (s) onMessage(e.userMessage()); false }
                d.forEach { it(ok) }
            }
        } finally { busy = false }
    }
}

private val CONTROLS = mapOf("focus_auto" to "automatické ostření", "focus" to "ostření", "exposure_auto" to "automatická expozice",
    "exposure" to "expozice", "brightness" to "jas obrazu", "contrast" to "kontrast", "power_line" to "frekvence sítě")

/** Prvek obrazu kamery: [key] v nastavení, [out] převede hodnotu na posuvníku na tu pro server. */
class ImageControl<T>(private val key: String, init: T, private val pump: ControlPump, private val out: (T) -> Any? = { it }) {
    private var saved = init
    var value by mutableStateOf(init)
        private set

    /** Během tažení: jen vyzkoušet v kameře. */
    fun live(v: T) { value = v; pump.push(mapOf(key to out(v)), save = false) }

    /** Uložit; když požadavek neprojde, vrátí se poslední uložená hodnota. */
    fun save(v: T = value) {
        value = v
        pump.push(mapOf(key to out(v)), save = true) { ok -> if (ok) saved = v else if (value == v) value = saved }
    }
}
