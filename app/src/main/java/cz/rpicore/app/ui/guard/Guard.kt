package cz.rpicore.app.ui.guard

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.AssistChip as MdAssistChip
import androidx.compose.material3.Button as MdButton
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox as MdCheckbox
import androidx.compose.material3.FilledIconButton as MdFilledIconButton
import androidx.compose.material3.FilledTonalButton as MdFilledTonalButton
import androidx.compose.material3.FilterChip as MdFilterChip
import androidx.compose.material3.IconButton as MdIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip as MdInputChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton as MdOutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton as MdSegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.material3.Slider as MdSlider
import androidx.compose.material3.Switch as MdSwitch
import androidx.compose.material3.TextButton as MdTextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import cz.rpicore.app.core.model.Perm

/*
 * Oprávnění na obrazovkách. Co kdo smí, hlídá server; tady jde jen o to nenabízet, co by odmítl.
 *
 * Karta s `need = listOf("config:camera")` je pro toho, kdo to oprávnění nemá, jen ke čtení: její prvky zešednou.
 * Zařídí to prvky odsud, jinak jsou stejné jako v Material 3. Obrazovka je importuje jmenovitě, takže mají
 * přednost před `material3.*`.
 */

/** Co smí tohle zařízení; null = ještě se to neví, nic se nezamyká. */
val LocalRights = compositionLocalOf<Set<String>?> { null }

/** Dají se tady prvky ovládat? */
val LocalMay = compositionLocalOf { true }

/** Smí tohle zařízení aspoň jedno z [needs]? */
@Composable
fun may(vararg needs: String): Boolean = LocalRights.current.let { have -> have == null || needs.any { Perm.allows(have, it) } }

/** Prvky uvnitř jsou jen pro toho, kdo má aspoň jedno z [needs]. */
@Composable
fun Only(vararg needs: String, content: @Composable () -> Unit) = CompositionLocalProvider(LocalMay provides may(*needs), content = content)

/** Co smí každý i v kartě jen pro čtení: obnovit, rozbalit, ukázat podrobnosti. */
@Composable
fun Free(content: @Composable () -> Unit) = CompositionLocalProvider(LocalMay provides true, content = content)

/** Červený text tlačítka, dokud se dá zmáčknout. */
@Composable
fun danger() = if (LocalMay.current) MaterialTheme.colorScheme.error else LocalContentColor.current

/** Pole, které se nedá měnit, musí jít dál přečíst. */
@Composable
fun fieldColors() = if (LocalMay.current) OutlinedTextFieldDefaults.colors() else MaterialTheme.colorScheme.run {
    OutlinedTextFieldDefaults.colors(disabledTextColor = onSurface, disabledLabelColor = onSurfaceVariant, disabledSupportingTextColor = onSurfaceVariant,
        disabledPlaceholderColor = onSurfaceVariant, disabledBorderColor = outlineVariant)
}

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, colors: ButtonColors = ButtonDefaults.buttonColors(),
           contentPadding: PaddingValues = ButtonDefaults.ContentPadding, content: @Composable RowScope.() -> Unit) =
    MdButton(onClick, modifier, enabled && LocalMay.current, colors = colors, contentPadding = contentPadding, content = content)

@Composable
fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MdFilledTonalButton(onClick, modifier, enabled && LocalMay.current, content = content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MdOutlinedButton(onClick, modifier, enabled && LocalMay.current, content = content)

@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MdTextButton(onClick, modifier, enabled && LocalMay.current, content = content)

@Composable
fun IconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) =
    MdIconButton(onClick, modifier, enabled && LocalMay.current, content = content)

@Composable
fun FilledIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = IconButtonDefaults.filledShape, content: @Composable () -> Unit) =
    MdFilledIconButton(onClick, modifier, enabled && LocalMay.current, shape, content = content)

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    MdSwitch(checked, onCheckedChange, modifier, enabled = enabled && LocalMay.current)

@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    MdCheckbox(checked, onCheckedChange, modifier, enabled && LocalMay.current)

@Composable
fun Slider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
           valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null) =
    MdSlider(value, onValueChange, modifier, enabled && LocalMay.current, valueRange, steps, onValueChangeFinished)

@Composable
fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
               leadingIcon: (@Composable () -> Unit)? = null) =
    MdFilterChip(selected, onClick, label, modifier, enabled && LocalMay.current, leadingIcon)

@Composable
fun InputChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
              trailingIcon: (@Composable () -> Unit)? = null) =
    MdInputChip(selected, onClick, label, modifier, enabled && LocalMay.current, trailingIcon = trailingIcon)

@Composable
fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
               leadingIcon: (@Composable () -> Unit)? = null) =
    MdAssistChip(onClick, label, modifier, enabled && LocalMay.current, leadingIcon)

@Composable
fun SingleChoiceSegmentedButtonRowScope.SegmentedButton(selected: Boolean, onClick: () -> Unit, shape: Shape, modifier: Modifier = Modifier, enabled: Boolean = true,
                                                        icon: @Composable () -> Unit = { SegmentedButtonDefaults.Icon(selected) }, label: @Composable () -> Unit) =
    MdSegmentedButton(selected, onClick, shape, modifier, enabled && LocalMay.current, icon = icon, label = label)
