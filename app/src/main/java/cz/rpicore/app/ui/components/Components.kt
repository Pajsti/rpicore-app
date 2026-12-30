package cz.rpicore.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import cz.rpicore.app.ui.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.model.ModStatus
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.ui.guard.FilledTonalButton
import cz.rpicore.app.ui.guard.LocalMay
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.Switch
import cz.rpicore.app.ui.guard.fieldColors
import cz.rpicore.app.ui.guard.may
import cz.rpicore.app.ui.theme.LocalSemantic

/** [need] = kdo nemá ani jedno z těch oprávnění, může se jen dívat: karta dostane štítek a její prvky zešednou. */
@Composable
fun SectionCard(
    title: String? = null,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    need: List<String> = emptyList(),
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val may = if (need.isEmpty()) LocalMay.current else may(*need.toTypedArray())
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = MaterialTheme.shapes.large,
    ) {
        CompositionLocalProvider(LocalMay provides may) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) { Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!may && need.isNotEmpty()) ReadOnlyBadge(need.first())
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
                }
            } else if (!may && need.isNotEmpty()) Box(Modifier.align(Alignment.End)) { ReadOnlyBadge(need.first()) }
            content()
        } }
    }
}

/** Štítek karty, ve které zařízení nesmí nic měnit; po klepnutí řekne, jaké oprávnění chybí. */
@Composable
fun ReadOnlyBadge(need: String) {
    var why by remember { mutableStateOf(false) }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Surface({ why = true }, color = color.copy(alpha = 0.12f), contentColor = color, shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Lock, null, Modifier.size(12.dp)); Spacer(Modifier.width(4.dp))
            Text("Jen čtení", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
    if (why) AlertDialog({ why = false }, title = { Text("Jen čtení") }, text = { Text("Potřebuješ oprávnění: ${Perm.label(need)}") },
        confirmButton = { TextButton({ why = false }) { Text("Zavřít") } })
}

/** Barva podle prahů jako `lvlColor(v, warn, crit)` ve WebUI. */
@Composable
fun levelColor(v: Double?, warn: Double, crit: Double): Color {
    val s = LocalSemantic.current
    return when { v == null -> s.muted; v >= crit -> s.err; v >= warn -> s.warn; else -> s.ok }
}

@Composable
/** Dlaždice s hodnotami vedle sebe: dvě na telefonu, čtyři na široké obrazovce. */
fun TileGrid(tiles: List<@Composable (Modifier) -> Unit>) = androidx.compose.foundation.layout.BoxWithConstraints {
    val cols = if (maxWidth < 600.dp) 2 else 4
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tiles.chunked(cols).forEach { row ->
            Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

@Composable
fun StatTile(icon: ImageVector, label: String, value: String, sub: String, pct: Double?, color: Color, modifier: Modifier = Modifier) {
    Card(modifier.semantics(mergeDescendants = true) {}, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            if (pct != null) LinearProgressIndicator(progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = color, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
        }
    }
}

@Composable
fun statusColor(s: ModStatus): Color {
    val sem = LocalSemantic.current
    return when (s) { ModStatus.RUNNING -> sem.ok; ModStatus.ERROR -> sem.err; ModStatus.STOPPED -> sem.warn; else -> sem.muted }
}

@Composable
fun StatusBadge(s: ModStatus) {
    val c = statusColor(s)
    Badge(s.label, c)
}

@Composable
fun Badge(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    Surface(color = color.copy(alpha = 0.16f), contentColor = color, shape = RoundedCornerShape(50)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Dot(color: Color, size: Int = 8) = Box(Modifier.size(size.dp).clip(CircleShape).background(color))

@Composable
fun Note(text: String, kind: NoteKind = NoteKind.INFO, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    val s = LocalSemantic.current
    val c = when (kind) { NoteKind.INFO -> MaterialTheme.colorScheme.onSurfaceVariant; NoteKind.WARN -> s.warn; NoteKind.ERR -> s.err; NoteKind.OK -> s.ok }
    Surface(modifier.fillMaxWidth(), color = c.copy(alpha = 0.10f), shape = MaterialTheme.shapes.medium) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (kind != NoteKind.INFO) { Icon(if (kind == NoteKind.OK) Icons.Default.CheckCircle else Icons.Default.Warning, null, tint = c, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = if (kind == NoteKind.INFO) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            action?.invoke()
        }
    }
}

enum class NoteKind { INFO, WARN, ERR, OK }

@Composable
fun KeyValue(key: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(key, Modifier.width(120.dp).padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "—" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null,
    mono: Boolean = false,
    lines: Int = 3,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .then(if (onClick != null) Modifier.clickable(LocalMay.current, onClick = onClick) else Modifier)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            leading != null -> { leading(); Spacer(Modifier.width(12.dp)) }
            icon != null -> {
                Box(Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(20.dp), tint = iconTint)
                }
                Spacer(Modifier.width(12.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, fontFamily = if (mono) FontFamily.Monospace else null)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(enabled = enabled && LocalMay.current) { onChange(!checked) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
fun Field(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    hint: String? = null, number: Boolean = false, password: Boolean = false, mono: Boolean = false,
    singleLine: Boolean = true, placeholder: String? = null, enabled: Boolean = true, uri: Boolean = false,
) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, enabled = enabled && LocalMay.current, colors = fieldColors(),
        supportingText = hint?.let { { Text(it) } }, singleLine = singleLine,
        placeholder = placeholder?.let { { Text(it) } },
        // Bez automatických oprav: z „http“ dělaly „https“ a měnily příkazy, cesty i názvy.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
            keyboardType = when { number -> KeyboardType.Number; password -> KeyboardType.Password; uri -> KeyboardType.Uri; else -> KeyboardType.Text }),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
/** Řada tlačítek, která se zalomí na další řádek, když se nevejde (dřív byla zabalená v jednom Row a tlačítka se mačkala). */
fun Buttons(content: @Composable RowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Flow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
fun Empty(text: String) = Text(text, Modifier.fillMaxWidth().padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Loading(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
fun LockedCard(perm: String) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Text("Nemáš oprávnění „${Perm.label(perm)}“ k této sekci.", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun ErrorCard(message: String, onRetry: (() -> Unit)? = null) {
    Note(message, NoteKind.ERR, action = onRetry?.let { { TextButton(onClick = it) { Text("Znovu") } } })
}

/** Potvrzovací dialog pro destruktivní/UNSAFE akce (ARCHITECTURE §11). */
@Composable
fun ConfirmDialog(title: String, text: String, confirm: String = "Potvrdit", danger: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = if (text.isEmpty()) null else ({ Text(text) }),
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) {
                Text(confirm, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
}

/** Stav potvrzení: `val c = rememberConfirm(); c.ask("…") { … }; c.Dialog()`. */
class ConfirmState {
    var pending by mutableStateOf<Triple<String, String, () -> Unit>?>(null)
    var danger by mutableStateOf(false)
    fun ask(title: String, text: String = "", danger: Boolean = true, action: () -> Unit) { this.danger = danger; pending = Triple(title, text, action) }
    @Composable fun Dialog() {
        pending?.let { (t, x, a) -> ConfirmDialog(t, x, if (danger) "Ano" else "OK", danger, { pending = null }, a) }
    }
}

@Composable fun rememberConfirm() = remember { ConfirmState() }

/** Prázdné řádky na konci výpisu (i před značkou konce dat z [I18n.raw]). */
private val OUTPUT_TAIL = Regex("\\s+(?=\\uE001*$)")

@Composable
fun OutputDialog(title: String, text: String, onDismiss: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(text.replace(OUTPUT_TAIL, ""), Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small)
                        .verticalScroll(rememberScrollState()).padding(10.dp),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
                extra?.invoke()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Zavřít") } },
    )
}

@Composable
fun SmallIconButton(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, enabled: Boolean = true) {
    val on = enabled && LocalMay.current
    androidx.compose.material3.IconButton(onClick = onClick, enabled = on) { Icon(icon, contentDescription = label, tint = if (on) tint else tint.copy(alpha = 0.4f)) }
}

@Composable
fun Divider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

@Composable
fun Mono(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)

@Composable
fun StartStopButtons(running: Boolean, onStart: () -> Unit, onStop: () -> Unit, onRestart: () -> Unit) {
    if (running) {
        OutlinedButton(onClick = onStop) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(4.dp)); Text("Zastavit") }
        OutlinedButton(onClick = onRestart) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(4.dp)); Text("Restart") }
    } else {
        FilledTonalButton(onClick = onStart) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Spustit") }
    }
}

@Composable
fun Reveal(visible: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(visible) { content() }

/** Mezera mezi ikonou a textem tlačítka. */
@Composable
fun Gap() = Spacer(Modifier.width(6.dp))
