package cz.rpicore.app.core.model

import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.str
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Časové pásmo Pi. Krmení, záznamy kamery i události mají místní čas Pi; telefon na cestách je jinde, takže se
 * podle vlastního pásma řídit nesmí. Všechny časy z domova se ukazují v domácím čase.
 */
object PiTime {
    @Volatile var zone: ZoneId = ZoneId.systemDefault()

    fun today(): LocalDate = LocalDate.now(zone)

    /** Pásmo z `host` v `/api/status`: jméno, jinak posun; starší server neposílá nic → rozdíl hodin Pi a telefonu. */
    fun parse(host: JsonObject?, nowMs: Long): ZoneId? {
        host?.get("tz").str?.let { name -> runCatching { ZoneId.of(name) }.getOrNull()?.let { return it } }
        val seconds = host?.get("utc_offset").int ?: host?.get("time").str?.let { offset(it, nowMs) } ?: return null
        val pi = runCatching { ZoneOffset.ofTotalSeconds(seconds) }.getOrNull() ?: return null
        // Stejný posun jako telefon → pásmo telefonu, to zná i letní čas.
        return ZoneId.systemDefault().takeIf { it.rules.getOffset(Instant.ofEpochMilli(nowMs)) == pi } ?: pi
    }

    private fun offset(time: String, nowMs: Long): Int? = runCatching {
        val diff = LocalDateTime.parse(time.replace(' ', 'T')).toEpochSecond(ZoneOffset.UTC) - nowMs / 1000
        Math.round(diff / 900.0).toInt() * 900
    }.getOrNull()
}
