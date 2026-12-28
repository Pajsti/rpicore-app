package cz.rpicore.app.core.data

import cz.rpicore.app.core.model.Status
import cz.rpicore.app.core.net.RpiClient
import cz.rpicore.app.core.net.RpiError
import cz.rpicore.app.core.net.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger

sealed interface ConnState {
    data object Idle : ConnState
    data object Online : ConnState
    data class Offline(val message: String, val auth: Boolean = false) : ConnState
}

/** Události odvozené klientem ze stavu (NOTIFICATIONS §4.3). */
sealed interface ClientEvent {
    data class ServerRestarted(val hostname: String) : ClientEvent
    data class Status(val status: cz.rpicore.app.core.model.Status, val previous: cz.rpicore.app.core.model.Status?) : ClientEvent
}

/**
 * Jediný zdroj pravdy o stavu serveru (`/api/status`) + koordinovaný polling (ARCHITECTURE §3.2).
 * Obrazovky a služby si berou „lease“ s požadovaným intervalem; koordinátor polluje nejkratším aktivním
 * intervalem a bez leasů nepolluje vůbec. Pi Zero 2 W tak dostane max. jeden `/api/status` za interval.
 */
class ServerRepository(private val client: RpiClient, private val scope: CoroutineScope) {
    private val _status = MutableStateFlow<Status?>(null)
    val status: StateFlow<Status?> = _status.asStateFlow()

    private val _conn = MutableStateFlow<ConnState>(ConnState.Idle)
    val conn: StateFlow<ConnState> = _conn.asStateFlow()

    private val _events = MutableSharedFlow<ClientEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ClientEvent> = _events.asSharedFlow()

    private val leases = mutableMapOf<Int, Long>()
    private val ids = AtomicInteger()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val fetchLock = Mutex()
    private var loop: Job? = null
    private var failures = 0

    inner class Lease internal constructor(private val id: Int) : Closeable {
        override fun close() { synchronized(leases) { leases.remove(id) }; wake.trySend(Unit) }
    }

    fun lease(intervalMs: Long): Lease {
        val id = ids.incrementAndGet()
        synchronized(leases) { leases[id] = intervalMs }
        ensureLoop()
        wake.trySend(Unit)
        return Lease(id)
    }

    /** Okamžité obnovení (po akci, pull-to-refresh). */
    fun refreshSoon() { ensureLoop(); wake.trySend(Unit) }

    suspend fun refresh(): Status? = fetchLock.withLock { fetch() }

    private fun interval(): Long? = synchronized(leases) { leases.values.minOrNull() }

    private fun ensureLoop() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            var forceOnce = true
            while (true) {
                val iv = interval()
                if (iv != null || forceOnce) {
                    forceOnce = false
                    fetchLock.withLock { fetch() }
                }
                // Při chybách zpomalit (max 30 s), ať se Pi/baterie netrápí.
                val wait = (iv ?: Long.MAX_VALUE).let { if (failures > 0) maxOf(it, (2_000L * failures).coerceAtMost(30_000)) else it }
                select<Unit> {
                    wake.onReceive { forceOnce = true }
                    if (wait != Long.MAX_VALUE) onTimeout(wait) { }
                }
            }
        }
    }

    private suspend fun fetch(): Status? = try {
        val s = Status.parse(client.get("/api/status"))
        val prev = _status.value
        s.host.zone?.let { cz.rpicore.app.core.model.PiTime.zone = it }
        _status.value = s
        _conn.value = ConnState.Online
        failures = 0
        if (prev != null && prev.host.hostname == s.host.hostname && s.host.uptimeS + 30 < prev.host.uptimeS) {
            _events.tryEmit(ClientEvent.ServerRestarted(s.host.hostname))
        }
        _events.tryEmit(ClientEvent.Status(s, prev))
        s
    } catch (e: RpiError) {
        failures++
        cz.rpicore.app.core.net.Redact.d("ServerRepository", "status failed: ${e.javaClass.simpleName}: ${e.message}")
        _conn.value = ConnState.Offline(if (e is RpiError.Timeout) "Spojení se přerušilo" else e.userMessage(), auth = e is RpiError.Unauthorized || e is RpiError.InvalidPassword || e is RpiError.Locked)
        null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        failures++
        _conn.value = ConnState.Offline(e.userMessage())
        null
    }

    fun clear() { _status.value = null; _conn.value = ConnState.Idle }
}
