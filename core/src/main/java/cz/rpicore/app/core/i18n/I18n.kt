package cz.rpicore.app.core.i18n

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Display-time translation Czech → English. The UI is written in Czech; when [lang] is "en", every
 * text shown goes through [tr], which uses the same dictionary as the WebUI (`i18n/en.json`):
 * whole-text match first, then a few number patterns, then known phrases inside the text.
 * Program logic never sees translated strings.
 */
object I18n {
    /** "cs" or "en". */
    @Volatile var lang: String = "cs"
        set(v) { field = if (v == "en") "en" else "cs"; cache.clear() }

    val isEnglish get() = lang == "en"
    val locale: Locale get() = if (isEnglish) Locale.UK else Locale.forLanguageTag("cs-CZ")

    /** "system" | "cs" | "en" → the language to use. */
    fun resolve(setting: String?): String = when (setting) {
        "en" -> "en"; "cs" -> "cs"
        else -> if (Locale.getDefault().language == "cs") "cs" else "en"
    }

    private val dict: Map<String, String> by lazy {
        val txt = I18n::class.java.getResourceAsStream("/i18n/en.json")?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
        (Json.parseToJsonElement(txt) as JsonObject).mapNotNull { (k, v) ->
            runCatching { k.lowercase() to v.jsonPrimitive.content }.getOrNull()
        }.toMap()
    }
    private val phraseRe: Regex by lazy {
        val keys = dict.keys.filter { it.length >= 4 || ' ' in it }.sortedByDescending { it.length }
        Regex("(?<![\\p{L}\\p{N}])(" + keys.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}])",
            setOf(RegexOption.IGNORE_CASE))
    }
    private val patterns = listOf(
        Regex("před (\\d+) (s|min|h|d)\\b", RegexOption.IGNORE_CASE) to "$1 $2 ago",
        Regex("(?<![\\p{L}])za (\\d+) (s|min|h|d)\\b", RegexOption.IGNORE_CASE) to "in $1 $2",
        Regex("Cyklus (\\d+) z (\\d+)") to "Cycle $1 of $2",
        Regex("(?<![\\p{L}])[dD]en (\\d+) z (\\d+)") to "day $1 of $2",
        Regex("(?<![\\p{L}])Den (\\d+)(?![\\p{L}])") to "Day $1",
        Regex("(\\d+) (skladeb|skladby|skladba|skl\\.)(?![\\p{L}])") to "$1 tracks",
    )
    private val cache = ConcurrentHashMap<String, String>()

    private fun matchCase(src: String, t: String): String {
        if (t.isEmpty() || src.isEmpty()) return t
        val up = src[0].isUpperCase()
        return when {
            up && t[0].isLowerCase() -> t.replaceFirstChar { it.uppercaseChar() }
            !up && t[0].isUpperCase() && (t.length < 2 || t[1].isLowerCase()) -> t.replaceFirstChar { it.lowercaseChar() }
            else -> t
        }
    }

    fun tr(s: String): String {
        if (!isEnglish || s.isBlank() || s.none { it.isLetter() }) return s
        cache[s]?.let { return it }
        val core = s.trim()
        val lead = s.substring(0, s.indexOf(core)); val trail = s.substring(lead.length + core.length)
        val out = dict[core.lowercase()]?.let { matchCase(core, it) } ?: run {
            var o = core
            for ((r, rep) in patterns) o = r.replace(o, rep)
            phraseRe.replace(o) { m -> dict[m.value.lowercase()]?.let { matchCase(m.value, it) } ?: m.value }
        }
        val res = lead + out + trail
        if (cache.size < 4000) cache[s] = res
        return res
    }
}
