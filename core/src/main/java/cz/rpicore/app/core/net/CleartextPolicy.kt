package cz.rpicore.app.core.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * ARCHITECTURE §4.4: network_security_config neumí CIDR, proto je cleartext povolen globálně
 * a omezuje se zde v kódu: http:// jen pro privátní/Tailscale/lokální adresy.
 */
object CleartextPolicy {

    fun isAllowed(url: HttpUrl): Boolean = url.isHttps || isPrivateHost(url.host)

    fun isPrivateHost(hostRaw: String): Boolean {
        val host = hostRaw.trim('[', ']').lowercase()
        if (host == "localhost") return true
        if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa") ||
            host.endsWith(".ts.net") || host.endsWith(".internal")) return true
        if (!host.contains('.') && !host.contains(':')) return true // jednoslabičný (MagicDNS „rpicore-tail“)
        ipv4(host)?.let { return isPrivateV4(it) }
        if (host.contains(':')) return isPrivateV6(host)
        return false
    }

    private fun ipv4(h: String): IntArray? {
        val p = h.split('.')
        if (p.size != 4) return null
        return IntArray(4) { i -> p[i].toIntOrNull()?.takeIf { it in 0..255 } ?: return null }
    }

    private fun isPrivateV4(a: IntArray): Boolean = when {
        a[0] == 10 -> true
        a[0] == 127 -> true
        a[0] == 172 && a[1] in 16..31 -> true
        a[0] == 192 && a[1] == 168 -> true
        a[0] == 169 && a[1] == 254 -> true
        a[0] == 100 && a[1] in 64..127 -> true // CGNAT / Tailscale 100.64.0.0/10
        else -> false
    }

    private fun isPrivateV6(h: String): Boolean =
        h == "::1" || h.startsWith("fe80:") || h.startsWith("fd") || h.startsWith("fc") // ULA vč. Tailscale fd7a:115c:a1e0::/48

    /** Port, na kterém běží RPIcore – doplní se k holé adrese („192.168.1.50“). */
    const val RPICORE_PORT = 8888

    /** Validace URL zadané uživatelem. Vrací normalizovaný základ (bez cesty) nebo chybovou hlášku. */
    fun validateBase(input: String, defaultPort: Int? = null): Result<HttpUrl> {
        var s = input.trim()
        if (s.isEmpty()) return Result.failure(IllegalArgumentException("Zadej adresu"))
        if (!s.contains("://")) {
            val host = s.substringBefore('/')
            if (defaultPort != null && !Regex(":\\d+$").containsMatchIn(host)) s = "$host:$defaultPort"
            s = "http://$s"
        }
        val url = s.toHttpUrlOrNull() ?: return Result.failure(IllegalArgumentException("Neplatná adresa"))
        if (!isAllowed(url)) return Result.failure(
            IllegalArgumentException("Nešifrované http:// je povoleno jen pro lokální síť a Tailscale – použij https://"))
        val base = url.newBuilder().encodedPath("/").query(null).fragment(null).build()
        return Result.success(base)
    }
}
