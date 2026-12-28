package cz.rpicore.app.core.i18n

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Display-time translation Czech → English. The UI is written in Czech; when [lang] is "en", every
 * text shown goes through [tr], which uses the same dictionary as the WebUI (`i18n/en.json`):
 * whole-text match first, then a few number patterns, then known phrases inside the text.
 * Program logic never sees translated strings. Data inside a text (a song title, a file name…) is marked
 * with [raw] and stays as it is.
 */
object I18n {
    /** "cs" or "en". */
    @Volatile var lang: String = "cs"
        set(v) { field = if (v == "en") "en" else "cs"; cache.clear() }

    val isEnglish get() = lang == "en"
    val locale: Locale get() = if (isEnglish) Locale.UK else Locale.forLanguageTag("cs-CZ")

    /** Day and month the way this language writes them, with the time: "28. 12. 19:33" / "28 Dec 19:33". */
    fun dayFormat(before: String = "", after: String = " H:mm"): DateTimeFormatter =
        DateTimeFormatter.ofPattern(before + (if (isEnglish) "d MMM" else "d. M.") + after, locale)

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
    /** Keys with `{}` are templates for texts with values in them: "{} záznamů" → "{} recordings". */
    private val templates: List<Pair<Regex, String>> by lazy {
        dict.filterKeys { "{}" in it }.map { (k, v) ->
            Regex("^" + k.split("{}").joinToString("(.+?)") { Regex.escape(it) } + "$",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) to v
        }.sortedByDescending { it.first.pattern.length }
    }
    private val phraseRe: Regex by lazy {
        val keys = dict.keys.filter { "{}" !in it && (it.length >= 4 || ' ' in it) }.sortedByDescending { it.length }
        Regex("(?<![\\p{L}\\p{N}])(" + keys.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}])",
            setOf(RegexOption.IGNORE_CASE))
    }
    private val patterns = listOf(
        Regex("před (\\d+(?:[.,]\\d+)?) (s|min|h|d)\\b", RegexOption.IGNORE_CASE) to "$1 $2 ago",
        Regex("(?<![\\p{L}])za (\\d+) (s|min|h|d)\\b", RegexOption.IGNORE_CASE) to "in $1 $2",
        Regex("Cyklus (\\d+) z (\\d+)") to "Cycle $1 of $2",
        Regex("(?<![\\p{L}])[dD]en (\\d+) z (\\d+)") to "day $1 of $2",
        Regex("(?<![\\p{L}])Den (\\d+)(?![\\p{L}])") to "Day $1",
        Regex("(?<![\\p{L}])den (\\d+)(?![\\p{L}])") to "day $1",
    )
    /** "1 skladba" → "1 track", "5 skladeb" → "5 tracks". */
    private val counted = listOf(
        "skladeb|skladby|skladba|skl\\." to "track", "souborů|soubory|soubor" to "file",
        "složek|složky|složka" to "folder", "cyklů|cykly|cyklus" to "cycle", "událostí|události|událost" to "event",
        "záznamů|záznamy|záznam" to "recording", "snímků|snímky|snímek" to "snapshot", "dní|dny|den" to "day",
    ).map { (forms, en) -> Regex("(\\d+) (?:$forms)(?!\\p{L})") to en }
    /** A short word, only when it stands alone: "Síť: restartováno", "Média, Síť". */
    private val alone = Regex("(^|[:,·] )(\\p{L}{2,3})(?=$|[:,]| [·★])")
    private val quotes = Regex("„([^“”]*)“")
    private val cache = ConcurrentHashMap<String, String>()

    /** Marks data in a text for [tr]: "Smazat ${raw(name)}?". Only for texts that are shown through [tr]. */
    fun raw(s: String?): String = if (s.isNullOrEmpty()) "" else "$OPEN${plain(s)}$CLOSE"

    /** The text without the marks of [raw]. */
    fun plain(s: String): String = if (s.indexOf(OPEN) < 0) s else s.filter { it != OPEN && it != CLOSE }

    // Private use characters: they don't occur in real texts and are neither letters nor digits.
    private const val OPEN = '\uE000'
    private const val CLOSE = '\uE001'
    private val rawRe = Regex("$OPEN([^$CLOSE]*)$CLOSE")

    private fun matchCase(src: String, t: String): String {
        if (t.isEmpty() || src.isEmpty() || src[0] == OPEN) return t
        val up = src[0].isUpperCase()
        return when {
            up && t[0].isLowerCase() -> t.replaceFirstChar { it.uppercaseChar() }
            !up && t[0].isUpperCase() && (t.length < 2 || t[1].isLowerCase()) -> t.replaceFirstChar { it.lowercaseChar() }
            else -> t
        }
    }

    /** A value inside a text can have known words in it, a path or an address can't. */
    private fun value(s: String) = if (s.any { it in "/\\@" }) s else translate(s)

    private fun fromTemplate(core: String): String? {
        for ((re, v) in templates) {
            val m = re.matchEntire(core) ?: continue
            val parts = v.split("{}")
            return buildString {
                parts.forEachIndexed { i, p -> append(p); m.groupValues.getOrNull(i + 1)?.let { if (i < parts.size - 1) append(value(it)) } }
            }
        }
        return null
    }

    private fun known(word: String) = dict[word.lowercase()]?.let { matchCase(word, it) } ?: word

    fun tr(s: String): String {
        if (s.indexOf(OPEN) < 0) return translate(s)
        if (!isEnglish) return plain(s)
        // The text is translated with numbers in place of the data, then the data goes back.
        val data = ArrayList<String>()
        val numbered = rawRe.replace(s) { m -> data.add(m.groupValues[1]); "$OPEN${data.size - 1}$CLOSE" }
        return plain(rawRe.replace(translate(numbered)) { m -> m.groupValues[1].toIntOrNull()?.let(data::getOrNull).orEmpty() })
    }

    private fun translate(s: String): String {
        if (!isEnglish || s.isBlank() || s.none { it.isLetter() }) return s
        cache[s]?.let { return it }
        val core = s.trim()
        val lead = s.substring(0, s.indexOf(core)); val trail = s.substring(lead.length + core.length)
        val out = dict[core.lowercase()]?.let { matchCase(core, it) } ?: fromTemplate(core)?.let { matchCase(core, it) } ?: run {
            var o = core
            for ((r, rep) in patterns) o = r.replace(o, rep)
            for ((r, en) in counted) o = r.replace(o) { m -> m.groupValues[1].let { n -> "$n $en" + if (n == "1") "" else "s" } }
            o = alone.replace(o) { m -> m.groupValues[1] + known(m.groupValues[2]) }
            quotes.replace(phraseRe.replace(o) { m -> known(m.value) }, "“$1”")
        }
        val res = lead + out + trail
        if (cache.size < 4000) cache[s] = res
        return res
    }
}
