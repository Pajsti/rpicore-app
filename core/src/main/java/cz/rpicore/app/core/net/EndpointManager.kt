package cz.rpicore.app.core.net

import cz.rpicore.app.core.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Výsledek sondy `GET /manifest.webmanifest` (veřejné, bez přihlášení). */
data class ProbeResult(val ok: Boolean, val latencyMs: Long?, val error: String?)

fun interface Prober {
    suspend fun probe(id: EndpointId, base: HttpUrl): ProbeResult
}

/**
 * Automatické přepínání lokální ⇄ Tailscale (ARCHITECTURE §4, IMPLEMENTATION_PLAN E4).
 * Jediný zdroj pravdy o aktivním endpointu; [RpiClient] si z něj bere base URL pro každý požadavek.
 */
class EndpointManager(
    private val scope: CoroutineScope,
    private val prober: Prober,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(EndpointState())
    val state: StateFlow<EndpointState> = _state.asStateFlow()

    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var offlineBackoff = 0
    private var phoneCfg: EndpointConfig? = null

    /** Hodinky: zapnout/vypnout cestu přes telefon ([PHONE_BASE] obslouží interceptor v appce hodinek). */
    fun setPhoneRelay(enabled: Boolean) {
        val cfg = EndpointConfig(EndpointId.PHONE, PHONE_BASE, enabled)
        if (phoneCfg == cfg) return
        phoneCfg = cfg
        _state.update { st -> st.copy(configs = st.configs + (EndpointId.PHONE to cfg)).reselect() }
        recheckNow()
    }

    fun start() {
        if (loop != null) return
        loop = scope.launch { runLoop() }
    }

    fun applySettings(s: AppSettings) {
        val local = s.localUrl.takeIf { it.isNotBlank() }?.let { CleartextPolicy.validateBase(it).getOrNull() }
        val ts = s.tailscaleUrl.takeIf { it.isNotBlank() }?.let { CleartextPolicy.validateBase(it).getOrNull() }
        val newCfg = mapOf(
            EndpointId.LOCAL to EndpointConfig(EndpointId.LOCAL, local, s.localEnabled),
            EndpointId.TAILSCALE to EndpointConfig(EndpointId.TAILSCALE, ts, s.tailscaleEnabled),
        ) + listOfNotNull(phoneCfg?.let { EndpointId.PHONE to it })
        val old = _state.value
        if (old.configs == newCfg && old.mode == s.endpointMode) return
        _state.update { st ->
            // Změněná URL → zahodit historii zdraví daného endpointu.
            val health = st.health.mapValues { (id, h) -> if (st.configs[id]?.base != newCfg[id]?.base) Health() else h }
            st.copy(configs = newCfg, mode = s.endpointMode, health = health).reselect()
        }
        recheckNow()
    }

    fun onNetworkChanged(net: NetState) {
        _state.update { st ->
            // Při změně sítě nevěřit starým výsledkům – zkusit hned znovu, hystereze 1 pokus.
            val health = st.health.mapValues { (_, h) -> h.copy(okStreak = 0, failStreak = maxOf(h.failStreak, EndpointSelector.FAIL_TO_LEAVE - 1)) }
            st.copy(net = net, health = health)
        }
        offlineBackoff = 0
        recheckNow()
    }

    /** Okamžitá kontrola (výpadek požadavku, ruční „Zkusit znovu“, změna sítě). */
    fun recheckNow() { trigger.trySend(Unit) }

    /** Skutečný požadavek uspěl → aktivní endpoint je zdravý (šetří sondy). */
    fun reportSuccess(id: EndpointId) {
        val st = _state.value
        val h = st.health(id)
        if (h.reachable && h.failStreak == 0) return
        _state.update { it.copy(health = it.health + (id to EndpointSelector.recordProbe(h, true, h.latencyMs, null, clock()))).reselect() }
    }

    /** Skutečný požadavek selhal na úrovni sítě → počítá se jako neúspěšná sonda + okamžitý recheck. */
    fun reportFailure(id: EndpointId, error: String) {
        _state.update { it.copy(health = it.health + (id to EndpointSelector.recordProbe(it.health(id), false, null, error, clock()))).reselect() }
        recheckNow()
    }

    /** Aktivní endpoint; pokud žádný není, spustí kontrolu a chvíli počká. */
    suspend fun awaitActive(timeoutMs: Long = 6_000): Pair<EndpointId, HttpUrl>? {
        _state.value.let { s -> s.active?.let { id -> s.activeBase?.let { return id to it } } }
        if (!_state.value.anyConfigured) return null
        recheckNow()
        val s = withTimeoutOrNull(timeoutMs) { state.first { it.active != null && it.activeBase != null } } ?: return null
        return s.active!! to s.activeBase!!
    }

    private fun EndpointState.reselect(): EndpointState {
        val now = clock()
        val sel = EndpointSelector.select(this, now)
        return if (sel != active) copy(active = sel, activeSinceMs = now) else this
    }

    private suspend fun probeAll() {
        val st = _state.value
        _state.update { it.copy(checking = true) }
        val jobs = st.configs.values.filter { it.usable }.map { cfg ->
            scope.async {
                val skip = when {
                    // Cesta přes telefon nepotřebuje IP síť hodinek (Bluetooth / cloud Data Layer).
                    cfg.id == EndpointId.PHONE -> null
                    !st.net.connected -> "Zařízení je offline"
                    // AUTO + bez Wi-Fi/Ethernetu: lokální adresu nezkoušet (šetří baterii, nemíří do cizí sítě).
                    cfg.id == EndpointId.LOCAL && st.mode == cz.rpicore.app.core.data.EndpointMode.AUTO && !st.net.hasLan -> "Nejsi na Wi-Fi"
                    else -> null
                }
                val r = if (skip != null) ProbeResult(false, null, skip) else prober.probe(cfg.id, cfg.base!!)
                // Každý výsledek zapsat hned – rychlá lokální adresa nečeká na pomalou/nedostupnou Tailscale.
                _state.update { cur ->
                    val h = EndpointSelector.recordProbe(cur.health(cfg.id), r.ok, r.latencyMs, r.error, clock())
                    val nh = if (skip != null) h.copy(reachable = false, skipped = skip, failStreak = EndpointSelector.FAIL_TO_LEAVE) else h
                    cur.copy(health = cur.health + (cfg.id to nh)).reselect()
                }
            }
        }
        jobs.awaitAll()
        _state.update { it.copy(checking = false) }
    }

    private suspend fun runLoop() {
        while (true) {
            if (_state.value.anyConfigured) probeAll()
            val st = _state.value
            val waitMs = when {
                !st.anyConfigured -> 60_000L
                st.active == null -> (3_000L shl offlineBackoff.coerceAtMost(3)).coerceAtMost(30_000L).also { offlineBackoff++ }
                // Druhý (neaktivní) endpoint se kontroluje častěji kvůli návratu domů.
                else -> { offlineBackoff = 0; if (st.active != EndpointId.LOCAL && st.mode == cz.rpicore.app.core.data.EndpointMode.AUTO) 15_000L else 45_000L }
            }
            select<Unit> {
                trigger.onReceive { }
                onTimeout(waitMs) { }
            }
            // Debounce: několik triggerů těsně po sobě = jedna sonda.
            delay(150)
            while (trigger.tryReceive().isSuccess) Unit
        }
    }

    companion object {
        fun parseBase(s: String): HttpUrl? = s.toHttpUrlOrNull()
        /** Jednoslovný hostitel → CleartextPolicy ho pustí; skutečně se nepřipojuje (interceptor hodinek). */
        val PHONE_BASE: HttpUrl = "http://rpicore-phone/".toHttpUrlOrNull()!!
    }
}
