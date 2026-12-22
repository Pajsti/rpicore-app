package cz.rpicore.app.ui.screens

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
    private var done = emptyList<() -> Unit>()

    fun push(v: Map<String, Any?>, save: Boolean, onDone: (() -> Unit)? = null) {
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
                try {
                    val errs = send(v, s)
                    if (s) onMessage(if (errs.isEmpty()) "Nastaveno" else "Kamera nepřijala: " + errs.joinToString())
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { if (s) onMessage(e.userMessage()) }
                d.forEach { it() }
            }
        } finally { busy = false }
    }
}
