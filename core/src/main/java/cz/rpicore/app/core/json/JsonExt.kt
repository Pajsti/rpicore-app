package cz.rpicore.app.core.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Tolerantní přístup k JSON odpovědím rpicore. Tvary odpovědí modulů nejsou verzované a MPD posílá
 * čísla jako řetězce ("volume": "100") – proto žádné striktní DTO, ale bezpečné převody s výchozími hodnotami.
 */
val RpiJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    allowSpecialFloatingPointValues = true // Python json.dumps umí NaN/Infinity
    explicitNulls = false
}

val JsonElement?.obj: JsonObject? get() = this as? JsonObject
val JsonElement?.arr: JsonArray? get() = this as? JsonArray
val JsonElement?.prim: JsonPrimitive? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }

val JsonElement?.str: String? get() = prim?.content
val JsonElement?.double: Double? get() = prim?.let { it.doubleOrNull ?: it.content.trim().toDoubleOrNull() }
val JsonElement?.long: Long? get() = prim?.let { it.longOrNull ?: it.content.trim().toDoubleOrNull()?.toLong() }
val JsonElement?.int: Int? get() = long?.toInt()
val JsonElement?.bool: Boolean? get() = prim?.let {
    it.booleanOrNull ?: when (it.content.trim().lowercase()) {
        "1", "on", "yes", "true" -> true
        "0", "off", "no", "false", "" -> false
        else -> null
    }
}

operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
operator fun JsonElement?.get(i: Int): JsonElement? = (this as? JsonArray)?.getOrNull(i)

fun JsonElement?.strOr(def: String = "") = str ?: def
fun JsonElement?.objects(): List<JsonObject> = arr?.mapNotNull { it as? JsonObject } ?: emptyList()
fun JsonElement?.strings(): List<String> = arr?.mapNotNull { it.str } ?: emptyList()

/** Převod Kotlin hodnot na JSON pro argumenty `/api/call`. */
fun Any?.toJsonElement(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJsonElement() })
    is Iterable<*> -> JsonArray(map { it.toJsonElement() })
    is Array<*> -> JsonArray(map { it.toJsonElement() })
    is Enum<*> -> JsonPrimitive(name)
    else -> JsonPrimitive(toString())
}

fun jsonObjectOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to v.toJsonElement() })

/** Hezký výpis pro generické zobrazení. */
val PrettyJson = Json { prettyPrint = true; allowSpecialFloatingPointValues = true }

/** Odstraní ANSI barevné kódy (reálné logy rpicore je obsahují). */
private val ANSI = Regex("\u001B\\[[0-9;]*[A-Za-z]")
fun String.stripAnsi(): String = replace(ANSI, "")
