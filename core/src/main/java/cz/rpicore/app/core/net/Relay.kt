package cz.rpicore.app.core.net

import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.long
import cz.rpicore.app.core.json.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Protokol hodinky ⇄ telefon (Wear Data Layer, `MessageClient.sendRequest`).
 *
 * Hodinky pošlou HTTP požadavek na RPIcore telefonu, telefon ho provede svým [RpiClient] (vlastní
 * endpoint, přihlášení) a vrátí odpověď. Zpráva: JSON hlavička, `\n`, tělo (binární). Data Layer
 * zprávy mají limit ~100 kB → telefon velké obrázky zmenší a ostatní odmítne ([MAX_BODY]).
 */
object Relay {
    const val CAP_PHONE = "rpicore_phone"
    const val PATH_HTTP = "/rpicore/http"
    const val PATH_PING = "/rpicore/ping"
    /** Jako ping, ale s heslem – jen na výslovnou žádost hodinek (první spuštění, „Převzít z telefonu“). */
    const val PATH_SYNC = "/rpicore/sync"
    const val CAP_WATCH = "rpicore_watch"
    /** HTTP na WLED pásek (jen JSON API) – telefon ho má v domácí síti, hodinky často ne. */
    const val PATH_WLED = "/rpicore/wled"

    fun wledAllowed(path: String) = WLED_PATH.matches(path)
    private val WLED_PATH = Regex("^/(json(/(state|info|si|nodes))?|presets\\.json)$")
    const val MAX_BODY = 92_000

    /** Kód odpovědi, když telefon RPIcore nedosáhne (síťová chyba, ne HTTP). */
    const val CODE_UNREACHABLE = 0
    /** Telefon požadavek odeslal, ale odpověď nepřišla – výsledek neznámý (UNSAFE se neopakuje). */
    const val CODE_MAYBE_SENT = -1

    /** Cesty, které telefon za hodinky neprovede (konzole, hesla, ACL – na hodinkách nejsou). */
    fun allowed(method: String, path: String): Boolean {
        val p = path.substringBefore('?')
        if (p == "/manifest.webmanifest" || p == "/rpicore/snapshot") return method == "GET"
        if (!p.startsWith("/api/")) return false
        return BLOCKED.none { p == it || p.startsWith("$it/") }
    }
    private val BLOCKED = listOf("/api/shell", "/api/password", "/api/acl", "/api/terminal", "/api/files/delete", "/api/portal")

    class Req(val method: String, val path: String, val contentType: String?, val body: ByteArray?, val timeoutMs: Long?)
    class Resp(val code: Int, val contentType: String?, val body: ByteArray, val error: String? = null)

    /** Odpověď na ping: jestli telefon dosáhne serveru + jeho nastavení (hodinky si ho převezmou). */
    data class Ping(
        val reachable: Boolean, val via: String?, val localUrl: String, val tailscaleUrl: String,
        val localEnabled: Boolean, val tailscaleEnabled: Boolean, val wledUrl: String, val password: String?,
    )

    fun encode(req: Req): ByteArray = frame(buildJsonObject {
        put("m", JsonPrimitive(req.method)); put("p", JsonPrimitive(req.path))
        req.contentType?.let { put("ct", JsonPrimitive(it)) }
        req.timeoutMs?.let { put("t", JsonPrimitive(it)) }
    }, req.body)

    fun decodeReq(data: ByteArray): Req {
        val (h, body) = unframe(data)
        return Req(h["m"].str ?: "GET", h["p"].str ?: "/", h["ct"].str, body.takeIf { it.isNotEmpty() }, h["t"].long)
    }

    fun encode(resp: Resp): ByteArray = frame(buildJsonObject {
        put("c", JsonPrimitive(resp.code))
        resp.contentType?.let { put("ct", JsonPrimitive(it)) }
        resp.error?.let { put("e", JsonPrimitive(it)) }
    }, resp.body)

    fun decodeResp(data: ByteArray): Resp {
        val (h, body) = unframe(data)
        return Resp(h["c"].int ?: CODE_UNREACHABLE, h["ct"].str, body, h["e"].str)
    }

    fun encode(p: Ping): ByteArray = buildJsonObject {
        put("ok", JsonPrimitive(p.reachable)); p.via?.let { put("via", JsonPrimitive(it)) }
        put("local", JsonPrimitive(p.localUrl)); put("ts", JsonPrimitive(p.tailscaleUrl))
        put("localOn", JsonPrimitive(p.localEnabled)); put("tsOn", JsonPrimitive(p.tailscaleEnabled))
        put("wled", JsonPrimitive(p.wledUrl)); p.password?.let { put("pw", JsonPrimitive(it)) }
    }.toString().toByteArray()

    fun decodePing(data: ByteArray): Ping {
        val o = RpiJson.parseToJsonElement(data.decodeToString()) as? JsonObject ?: JsonObject(emptyMap())
        return Ping(o["ok"].bool == true, o["via"].str, o["local"].str.orEmpty(), o["ts"].str.orEmpty(),
            o["localOn"].bool != false, o["tsOn"].bool != false, o["wled"].str.orEmpty(), o["pw"].str)
    }

    private fun frame(header: JsonObject, body: ByteArray?): ByteArray {
        val h = header.toString().toByteArray()
        return ByteArray(h.size + 1 + (body?.size ?: 0)).also {
            h.copyInto(it); it[h.size] = '\n'.code.toByte(); body?.copyInto(it, h.size + 1)
        }
    }

    private fun unframe(data: ByteArray): Pair<JsonObject, ByteArray> {
        val nl = data.indexOf('\n'.code.toByte()).takeIf { it >= 0 } ?: data.size
        val h = runCatching { RpiJson.parseToJsonElement(data.copyOfRange(0, nl).decodeToString()) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
        return h to if (nl < data.size) data.copyOfRange(nl + 1, data.size) else ByteArray(0)
    }
}
