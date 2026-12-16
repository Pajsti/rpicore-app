package cz.rpicore.app.service.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Hlasitost z hardwarových tlačítek → server (ARCHITECTURE §7.3):
 *  * lokální hodnota se mění okamžitě (systémový panel reaguje bez čekání na síť),
 *  * odesílá se vždy jen **poslední absolutní hodnota** po [debounceMs] (`set_volume` na serveru zapisuje
 *    config na SD kartu při každém volání → dlouhé držení tlačítka nesmí udělat desítky zápisů),
 *  * max. 1 požadavek v letu; co přijde mezitím, se po návratu pošle jako jedna hodnota,
 *  * [ANTI_FLICKER_MS] po lokální změně se ignorují hodnoty ze serveru (polling by vracel starou hodnotu),
 *  * po chybě sítě se poslední hodnota zkusí poslat znovu (coalescing buffer).
 */
class VolumeController(
    private val scope: CoroutineScope,
    var debounceMs: Long = 120,
    private val clock: () -> Long = System::currentTimeMillis,
    private val send: suspend (Int) -> Unit,
) {
    private val _volume = MutableStateFlow<Int?>(null)
    val volume: StateFlow<Int?> = _volume.asStateFlow()

    private var target: Int? = null
    private var lastSent: Int? = null
    private var lastLocalAt = 0L
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    /** Počet skutečně odeslaných požadavků (pro testy a diagnostiku). */
    var sentCount = 0
        private set

    fun adjust(delta: Int) {
        val base = target ?: _volume.value ?: return
        set(base + delta)
    }

    fun set(v: Int) {
        val nv = v.coerceIn(0, 100)
        target = nv
        _volume.value = nv
        lastLocalAt = clock()
        ensureJob()
        kick.trySend(Unit)
    }

    /** Hodnota ze serveru (status/polling). Vrací hodnotu, kterou má UI/systém zobrazit. */
    fun onServerValue(v: Int?): Int? {
        if (v == null || v < 0) return _volume.value
        if (clock() - lastLocalAt < ANTI_FLICKER_MS || (target != null && target != lastSent)) return _volume.value
        target = null
        lastSent = v
        _volume.value = v
        return v
    }

    /** Server je zdroj pravdy – po změně cíle (PLAYER/BT) zapomenout lokální stav. */
    fun reset(v: Int?) { target = null; lastSent = v; _volume.value = v; lastLocalAt = 0 }

    private fun ensureJob() {
        if (job?.isActive == true) return
        job = scope.launch {
            var failures = 0
            while (true) {
                kick.receive()
                delay(debounceMs)
                while (true) {
                    val t = target ?: break
                    if (t == lastSent) break
                    try {
                        send(t)
                        sentCount++
                        lastSent = t
                        failures = 0
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Síť: počkat a poslat poslední hodnotu znovu (idempotentní absolutní hodnota).
                        failures++
                        if (failures > 5) { failures = 0; break }
                        delay(500L * failures)
                    }
                }
            }
        }
    }

    companion object { const val ANTI_FLICKER_MS = 1_500L }
}
