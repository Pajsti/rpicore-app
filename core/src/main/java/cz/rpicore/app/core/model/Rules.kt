package cz.rpicore.app.core.model

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.i18n.I18n.tr
import cz.rpicore.app.core.json.*
import kotlinx.serialization.json.JsonElement
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.format.TextStyle

/**
 * What rules and physical buttons can be made of. The server knows the commands and their names
 * (`automation.rule_commands`), the panel has the same functions in dashboard.html (cmdFind, cmdSay, cmdMatch).
 */
class RuleCommands(val conditions: List<Item> = emptyList(), val actions: List<Item> = emptyList()) {
    enum class Kind { CONDITION, ACTION }

    /** One line of the list. A part of [cmd] in braces is an example of a value, [say] is its text in a finished rule. */
    data class Item(val group: String, val cmd: String, val name: String, val say: String? = null, val value: String? = null) {
        private val open = cmd.indexOf('{')
        private val close = cmd.lastIndexOf('}')
        /** The command without the braces. */
        val text: String = cmd.filter { it != '{' && it != '}' }
        /** Where the example is in [text], null = there is nothing to replace. */
        val example: IntRange? = if (open in 0 until close) open until close - 1 else null
        internal val before = if (example != null) cmd.substring(0, open) else cmd
        internal val after = if (example != null) cmd.substring(close + 1) else ""
        val title: String get() = tr(name).replace("%s", value.orEmpty())
    }

    fun list(kind: Kind) = if (kind == Kind.CONDITION) conditions else actions

    /** What a command is and the value in it, null = there is nothing like it in the list. */
    fun find(kind: Kind, cmd: String): Pair<Item, String>? {
        list(kind).firstOrNull { it.cmd == cmd }?.let { return it to it.value.orEmpty() }
        return list(kind).filter { it.example != null && cmd.length > it.before.length + it.after.length && cmd.startsWith(it.before) && cmd.endsWith(it.after) }
            .maxByOrNull { it.before.length + it.after.length }
            ?.let { it to cmd.substring(it.before.length, cmd.length - it.after.length) }
    }

    /** A command in words, "přepnout kameru na Pryč"; null = not in the list. */
    fun say(kind: Kind, cmd: String): String? {
        val (item, v) = find(kind, cmd) ?: return null
        val value = if (cmd.startsWith("day:")) days(v) else v
        return tr(item.say ?: item.name).replaceFirstChar { it.lowercaseChar() }.replace("%s", value)
    }

    private fun words(kind: Kind, cmds: List<String>, join: String) = cmds.joinToString(join) { say(kind, it) ?: it }

    /** A whole rule in one sentence: "Když je 7:00 a je všední den → nakrmit". */
    fun sentence(triggers: List<String>, actions: List<String>, any: Boolean): String {
        val en = I18n.isEnglish
        val join = if (any) (if (en) " or " else " nebo ") else (if (en) " and " else " a ")
        return (if (en) "When " else "Když ") + words(Kind.CONDITION, triggers, join) + " → " + words(Kind.ACTION, actions, ", ")
    }

    /** The lines that have all the typed words in them, the ones that begin with them first. */
    fun match(kind: Kind, query: String): List<Item> {
        val words = fold(query).split(blanks).filter { it.isNotEmpty() }
        val starts = words.map { Regex("[^\\p{L}\\p{N}]" + Regex.escape(it)) }
        return list(kind).mapNotNull { x ->
            val hay = " " + fold(listOf(x.text, x.name, x.value.orEmpty(), tr(x.name), x.group, tr(x.group)).joinToString(" "))
            when {
                words.any { it !in hay } -> null
                x.text.startsWith(query.trim()) -> 0 to x
                starts.all { it.containsMatchIn(hay) } -> 1 to x
                else -> 2 to x
            }
        }.sortedBy { it.first }.map { it.second }
    }

    companion object {
        private val blanks = Regex("\\s+")
        private val marks = Regex("\\p{Mn}+")
        private val day = Regex("[a-z]{3}")
        private val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

        private fun fold(s: String) = marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()

        /** "mon-fri" → "po–pá" */
        private fun days(v: String) = day.replace(v) { m ->
            DAYS.indexOf(m.value).takeIf { it >= 0 }?.let { DayOfWeek.of(it + 1).getDisplayName(TextStyle.SHORT, I18n.locale) } ?: m.value
        }.replace(",", ", ").replace("-", "–")

        fun parse(j: JsonElement?): RuleCommands {
            fun items(key: String) = j[key].objects().mapNotNull { o ->
                Item(o["group"].strOr(), o["cmd"].str ?: return@mapNotNull null, o["name"].strOr(), o["say"].str, o["value"].str)
            }
            return RuleCommands(items("conditions"), items("actions"))
        }
    }
}
