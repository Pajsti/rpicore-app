package cz.rpicore.wear

import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.net.CleartextPolicy
import cz.rpicore.app.core.net.Relay
import cz.rpicore.app.core.net.RpiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** WLED JSON API: přímo z Wi-Fi hodinek, jinak přes telefon (ten je v domácí síti). */
class Wled(private val g: WatchGraph) {
    private val http = cz.rpicore.app.core.net.Http10.client().newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()

    suspend fun get(path: String): JsonElement = exec("GET", path, null)
    suspend fun post(path: String, body: JsonElement): JsonElement = exec("POST", path, body.toString().toByteArray())

    private suspend fun exec(method: String, path: String, body: ByteArray?): JsonElement = withContext(Dispatchers.IO) {
        val base = CleartextPolicy.validateBase(g.settings.current.wledUrl).getOrNull() ?: throw RpiError.Protocol("Adresa WLED není nastavená")
        val direct = if (g.endpoints.state.value.net.hasLan) runCatching {
            http.newCall(Request.Builder().url(base.resolve(path)!!).method(method, body?.toRequestBody(JSON)).build()).execute().use { r ->
                if (r.code != 200) throw RpiError.Server(r.code)
                r.body.string()
            }
        } else null
        val text = direct?.getOrNull() ?: run {
            val raw = try {
                g.phone.request(Relay.PATH_WLED, Relay.encode(Relay.Req(method, path, "application/json", body, 5_000)), 9_000)
            } catch (e: Exception) {
                throw direct?.exceptionOrNull()?.let { RpiError.Unreachable("WLED neodpovídá") } ?: RpiError.Unreachable(e.message ?: "Telefon nedostupný")
            }
            val r = Relay.decodeResp(raw)
            if (r.code != 200) throw if (r.code <= 0) RpiError.Unreachable(r.error ?: "WLED neodpovídá") else RpiError.Server(r.code)
            r.body.decodeToString()
        }
        RpiJson.parseToJsonElement(text)
    }

    private companion object { val JSON = "application/json".toMediaType() }
}
