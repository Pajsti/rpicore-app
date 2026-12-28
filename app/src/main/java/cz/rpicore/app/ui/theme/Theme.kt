package cz.rpicore.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import cz.rpicore.app.core.data.ThemeMode

/** Stavové barvy jako ve WebUI (`--green/--yellow/--red/--blue`, `--accent2`). */
@Immutable
data class Semantic(val ok: Color, val warn: Color, val err: Color, val info: Color, val accent2: Color, val muted: Color, val card2: Color, val line: Color)

val LocalSemantic = staticCompositionLocalOf { DarkSemantic }

private val DarkSemantic = Semantic(Color(0xFF45B483), Color(0xFFD9A23C), Color(0xFFE5675D), Color(0xFF2F8CFF), Color(0xFF4EA3A6), Color(0xFF969CA4), Color(0xFF262A2F), Color(0xFF2D3137))
private val LightSemantic = Semantic(Color(0xFF1E8A5A), Color(0xFFA8740F), Color(0xFFC8463B), Color(0xFF1672E6), Color(0xFF2B8A8C), Color(0xFF596068), Color(0xFFF1F2F4), Color(0xFFCBD0D6))

// Paleta „grafit“ z dashboard.html: modrá na šedé, stejné hodnoty jako ve WebUI.
private val RpiDark = darkColorScheme(
    primary = Color(0xFF2F8CFF), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFF1B3A63), onPrimaryContainer = Color(0xFFD3E5FF), secondary = Color(0xFF2F8CFF), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFF223A59), onSecondaryContainer = Color(0xFFD3E5FF), tertiary = Color(0xFF4EA3A6), onTertiary = Color(0xFF06292A), background = Color(0xFF16181B), onBackground = Color(0xFFE4E6E9), surface = Color(0xFF16181B), onSurface = Color(0xFFE4E6E9), surfaceVariant = Color(0xFF262A2F), onSurfaceVariant = Color(0xFF969CA4), surfaceContainerLowest = Color(0xFF121416), surfaceContainerLow = Color(0xFF1A1D20), surfaceContainer = Color(0xFF1F2226), surfaceContainerHigh = Color(0xFF262A2F), surfaceContainerHighest = Color(0xFF2D3137), outline = Color(0xFF3A3F46), outlineVariant = Color(0xFF2D3137), error = Color(0xFFE5675D), onError = Color(0xFF3B0A0A), errorContainer = Color(0xFF4A1F1C), onErrorContainer = Color(0xFFFFDAD6),
)
private val RpiLight = lightColorScheme(
    primary = Color(0xFF1672E6), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFD5E6FD), onPrimaryContainer = Color(0xFF0A2F61), secondary = Color(0xFF1672E6), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFDCE9FB), onSecondaryContainer = Color(0xFF0F4384), tertiary = Color(0xFF2B8A8C), onTertiary = Color(0xFFFFFFFF), background = Color(0xFFF1F2F4), onBackground = Color(0xFF1B1E22), surface = Color(0xFFF1F2F4), onSurface = Color(0xFF1B1E22), surfaceVariant = Color(0xFFF1F2F4), onSurfaceVariant = Color(0xFF596068), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFFFFF), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF1F2F4), surfaceContainerHighest = Color(0xFFE3E6EA), outline = Color(0xFFB4BAC3), outlineVariant = Color(0xFFCBD0D6), error = Color(0xFFC8463B), onError = Color(0xFFFFFFFF), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

@Composable
fun isDark(mode: ThemeMode) = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }

@Composable
fun RpicoreTheme(mode: ThemeMode, dynamic: Boolean, content: @Composable () -> Unit) {
    val dark = isDark(mode)
    val ctx = LocalContext.current
    val scheme: ColorScheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> RpiDark
        else -> RpiLight
    }
    CompositionLocalProvider(LocalSemantic provides if (dark) DarkSemantic else LightSemantic) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp)),
            content = content,
        )
    }
}
