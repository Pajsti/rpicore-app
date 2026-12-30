package cz.rpicore.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.RuleCommands
import cz.rpicore.app.core.model.RuleCommands.Kind
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Button
import cz.rpicore.app.ui.guard.fieldColors
import cz.rpicore.app.ui.guard.LocalMay
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.i18n.Icon
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** One command of a rule or a button as it's being typed. */
@Stable
internal class CommandState(command: String = "") {
    var field by mutableStateOf(TextFieldValue(command, TextRange(command.length)))
    /** The value in it is still the example from the list. */
    var example by mutableStateOf(false)
    val command get() = field.text.trim()
}

/** The field whose list is open: only one is at a time, with everything there is or only what fits the typed text. */
@Stable
internal class OpenList {
    var of by mutableStateOf<CommandState?>(null); private set
    var all by mutableStateOf(false); private set
    fun show(field: CommandState, all: Boolean) { of = field; this.all = all }
    fun close() { of = null }
}

/** The rule in the form: a new one (without [id]), or a saved one that is being changed. */
@Stable
internal class RuleDraft(val id: String? = null, name: String = "", triggers: List<String> = emptyList(), actions: List<String> = emptyList(), match: String = "all") {
    var name by mutableStateOf(name)
    var match by mutableStateOf(match)
    val triggers = triggers.ifEmpty { listOf("") }.map { CommandState(it) }.toMutableStateList()
    val actions = actions.ifEmpty { listOf("") }.map { CommandState(it) }.toMutableStateList()
    /** It came filled in, so there is something to cancel. */
    val filled = name.isNotEmpty()

    constructor(saved: JsonObject) : this(saved["id"].str, saved["name"].strOr(), saved.triggers(), saved.actions(), saved["match"].strOr("all"))
}

// An older server and rules with only one condition or action have it as one text.
internal fun JsonObject.triggers() = this["triggers"].strings().ifEmpty { listOfNotNull(this["trigger"].str) }
internal fun JsonObject.actions() = this["actions"].strings().ifEmpty { listOfNotNull(this["action"].str) }

/** A field for a command with a list under it: all commands, or those that fit what is typed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommandField(label: String, kind: Kind, commands: RuleCommands, state: CommandState, list: OpenList, sample: String, onRemove: (() -> Unit)? = null) {
    val command = state.command
    val known = commands.list(kind).isNotEmpty()
    val open = list.of === state
    val items = remember(commands, kind, open, open && list.all, if (open) command else "") {
        when { !open -> emptyList(); list.all -> commands.list(kind); else -> commands.match(kind, command) }
    }
    val said = remember(commands, kind, command) { if (command.isEmpty()) null else commands.say(kind, command) }
    val hint = when {
        said != null -> raw(if (state.example) said + " · " + tr("Přepiš na svoji hodnotu") else said)
        known && open && !list.all && items.isEmpty() -> "V seznamu nic takového není"
        else -> null
    }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val view = remember { BringIntoViewRequester() }
    // The list opens under the field, both of them have to be above the keyboard (which takes a moment to open).
    LaunchedEffect(open, items.size.coerceAtMost(6), focused, WindowInsets.isImeVisible) { if (items.isNotEmpty()) { delay(300); view.bringIntoView() } }

    fun pick(x: RuleCommands.Item) {
        val part = x.example
        state.field = TextFieldValue(x.text, if (part != null) TextRange(part.first, part.last + 1) else TextRange(x.text.length))
        state.example = part != null
        list.close()
        if (part != null) focus.requestFocus() else focusManager.clearFocus()
    }

    Column(Modifier.bringIntoViewRequester(view)) {
        Row {
            OutlinedTextField(state.field, { new ->
                val typed = new.text != state.field.text
                state.field = new
                if (typed) { state.example = false; if (known) list.show(state, all = new.text.isBlank()) }
            }, Modifier.weight(1f).focusRequester(focus).onFocusChanged { f ->
                if (f.isFocused && !focused && known && command.isEmpty()) list.show(state, all = true)
                if (!f.isFocused && focused && list.of === state) list.close()
                focused = f.isFocused
            }, enabled = LocalMay.current, colors = fieldColors(), label = { Text(label) }, singleLine = true,
                placeholder = { Text(if (known) "Vyber ze seznamu, nebo piš" else raw(sample)) },
                supportingText = hint?.let { { Text(it) } },
                trailingIcon = if (!known) null else ({
                    SmallIconButton(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Ukázat všechny možnosti",
                        { if (open && list.all) list.close() else list.show(state, all = true) })
                }),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions { list.close(); focusManager.clearFocus() },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            onRemove?.let {
                Box(Modifier.padding(top = 12.dp)) { SmallIconButton(Icons.Default.Close, if (kind == Kind.CONDITION) "Odebrat podmínku" else "Odebrat akci", it) }
            }
        }
        if (items.isNotEmpty()) Surface(Modifier.fillMaxWidth().padding(top = 4.dp), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            LazyColumn(Modifier.heightIn(max = 260.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                items.forEachIndexed { n, x ->
                    if (list.all && x.group != items.getOrNull(n - 1)?.group) item {
                        Text(x.group, Modifier.padding(start = 14.dp, end = 14.dp, top = if (n == 0) 4.dp else 12.dp, bottom = 2.dp),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    item {
                        Column(Modifier.fillMaxWidth().clickable { pick(x) }.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 5.dp), Arrangement.Center) {
                            Text(raw(x.title), style = MaterialTheme.typography.bodyMedium)
                            Text(raw(x.text), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** Conditions or actions of a rule: more fields under each other, the last one can't be removed. */
@Composable
private fun CommandFields(kind: Kind, commands: RuleCommands, fields: MutableList<CommandState>, list: OpenList) {
    val condition = kind == Kind.CONDITION
    fields.forEach { s ->
        key(s) {
            CommandField(if (condition) "Podmínka" else "Akce", kind, commands, s, list, if (condition) "time:7:30" else "gpio:set:18:HIGH",
                if (fields.size > 1) ({ fields.remove(s) }) else null)
        }
    }
    if (commands.list(kind).isNotEmpty()) TextButton({ CommandState().let { fields.add(it); list.show(it, all = true) } }) {
        Icon(Icons.Default.Add, null); Gap(); Text(if (condition) "Přidat podmínku" else "Přidat akci")
    }
}

/** The form for a new rule or for a change of a saved one. [onSave] gets the filled in conditions and actions. */
@Composable
internal fun RuleForm(draft: RuleDraft, commands: RuleCommands, list: OpenList, enabled: Boolean, onCancel: () -> Unit, onSave: (List<String>, List<String>) -> Unit) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(draft) { if (draft.filled) { delay(100); view.bringIntoView() } }
    BackHandler(list.of != null) { list.close() }
    Column(Modifier.bringIntoViewRequester(view), Arrangement.spacedBy(8.dp)) {
        Text(if (draft.id == null) "Nové pravidlo" else "Upravit pravidlo", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Field("Název", draft.name, { draft.name = it })
        Text("Když", style = MaterialTheme.typography.labelLarge)
        if (draft.triggers.size > 1) Choice("Podmínky", listOf("all" to "Musí platit všechny", "any" to "Stačí jedna"), draft.match) { draft.match = it }
        CommandFields(Kind.CONDITION, commands, draft.triggers, list)
        Text("Pak", style = MaterialTheme.typography.labelLarge)
        CommandFields(Kind.ACTION, commands, draft.actions, list)
        Buttons {
            fun texts(l: List<CommandState>) = l.map { it.command }.filter { it.isNotEmpty() }
            Button(enabled = enabled, onClick = { list.close(); onSave(texts(draft.triggers), texts(draft.actions)) }) {
                Icon(if (draft.id == null) Icons.Default.Add else Icons.Default.Check, null); Gap(); Text(if (draft.id == null) "Přidat pravidlo" else "Uložit pravidlo")
            }
            if (draft.filled) OutlinedButton({ list.close(); onCancel() }) { Text("Zrušit") }
        }
    }
}
