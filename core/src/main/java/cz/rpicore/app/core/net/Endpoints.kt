package cz.rpicore.app.core.net

import cz.rpicore.app.core.data.EndpointMode
import okhttp3.HttpUrl

/** PHONE = hodinky posílají požadavky přes spárovaný telefon (Wear Data Layer); telefon sám ho nepoužívá. */
enum class EndpointId(val label: String) { LOCAL("Lokální"), TAILSCALE("Tailscale"), PHONE("Přes telefon") }

data class EndpointConfig(val id: EndpointId, val base: HttpUrl?, val enabled: Boolean) {
    val usable get() = enabled && base != null
}

data class Health(
    val reachable: Boolean = false,
    val latencyMs: Long? = null,
    val okStreak: Int = 0,
    val failStreak: Int = 0,
    val okSinceMs: Long? = null,
    val lastCheckMs: Long? = null,
    val lastError: String? = null,
    val skipped: String? = null, // důvod, proč se nezkouší (např. „není Wi-Fi“)
)

/** [mobile] = internet jde přes mobilní data (i pod VPN). */
data class NetState(val connected: Boolean = true, val hasLan: Boolean = true, val vpn: Boolean = false, val mobile: Boolean = false)

data class EndpointState(
    val mode: EndpointMode = EndpointMode.AUTO,
    val configs: Map<EndpointId, EndpointConfig> = emptyMap(),
    val health: Map<EndpointId, Health> = EndpointId.entries.associateWith { Health() },
    val active: EndpointId? = null,
    val activeSinceMs: Long = 0,
    val net: NetState = NetState(),
    val checking: Boolean = false,
) {
    val activeBase: HttpUrl? get() = active?.let { configs[it]?.base }
    fun health(id: EndpointId) = health[id] ?: Health()
    val anyConfigured get() = configs.values.any { it.usable }
}

/**
 * Čistá rozhodovací logika výběru endpointu (ARCHITECTURE §4.2) – bez I/O, testovatelná.
 * Hystereze: aktivní se opouští po [FAIL_TO_LEAVE] selháních; na lokální se vrací po [OK_TO_RETURN]
 * úspěších a [STABLE_MS] stability.
 */
object EndpointSelector {
    const val FAIL_TO_LEAVE = 2
    const val OK_TO_RETURN = 2
    const val STABLE_MS = 10_000L

    fun select(s: EndpointState, now: Long): EndpointId? {
        val usable = s.configs.values.filter { it.usable }.map { it.id }.toSet()
        fun ok(id: EndpointId) = id in usable && s.health(id).reachable
        fun failing(id: EndpointId) = s.health(id).failStreak >= FAIL_TO_LEAVE
        return when (s.mode) {
            EndpointMode.FORCE_LOCAL -> EndpointId.LOCAL.takeIf { it in usable }
            EndpointMode.FORCE_TAILSCALE -> EndpointId.TAILSCALE.takeIf { it in usable }
            EndpointMode.AUTO -> {
                val cur = s.active?.takeIf { it in usable }
                val local = EndpointId.LOCAL
                val ts = EndpointId.TAILSCALE
                val phone = EndpointId.PHONE
                fun stable(id: EndpointId) = ok(id) && s.health(id).okStreak >= OK_TO_RETURN &&
                    now - (s.health(id).okSinceMs ?: now) >= STABLE_MS
                when {
                    // Na Tailscale / přes telefon a lokální je stabilně zpět → vrátit se domů.
                    (cur == ts || cur == phone) && stable(local) -> local
                    // Přes telefon a přímá Tailscale je stabilní → přímo (rychlejší, nezávislé na telefonu).
                    cur == phone && stable(ts) -> ts
                    // Aktivní drží, dokud nepadne FAIL_TO_LEAVE×.
                    cur != null && !failing(cur) -> cur
                    // Výběr nového: lokální > Tailscale > přes telefon.
                    ok(local) -> local
                    ok(ts) -> ts
                    ok(phone) -> phone
                    else -> null
                }
            }
        }
    }

    fun recordProbe(h: Health, ok: Boolean, latency: Long?, error: String?, now: Long): Health =
        if (ok) h.copy(
            reachable = true, latencyMs = latency, okStreak = h.okStreak + 1, failStreak = 0,
            okSinceMs = if (h.reachable) h.okSinceMs ?: now else now, lastCheckMs = now, lastError = null, skipped = null,
        ) else h.copy(
            reachable = h.reachable && h.failStreak + 1 < FAIL_TO_LEAVE, latencyMs = null, okStreak = 0,
            failStreak = h.failStreak + 1, okSinceMs = if (h.failStreak + 1 >= FAIL_TO_LEAVE) null else h.okSinceMs,
            lastCheckMs = now, lastError = error, skipped = null,
        )
}
