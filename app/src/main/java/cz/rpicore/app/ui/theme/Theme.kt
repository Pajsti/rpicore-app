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

private val DarkSemantic = Semantic(Color(0xFF2CCF9A), Color(0xFFF5B83D), Color(0xFFF37272), Color(0xFF5AA7FF), Color(0xFF22D3A5), Color(0xFF8A93A6), Color(0xFF1C2230), Color(0xFF242B38))
private val LightSemantic = Semantic(Color(0xFF0F9F73), Color(0xFFB97C05), Color(0xFFD94848), Color(0xFF2F7FE0), Color(0xFF0F9F73), Color(0xFF596273), Color(0xFFF1F3F7), Color(0xFFE2E5EC))

// Paleta z dashboard.html (ARCHITECTURE §8.2)
private val RpiDark = darkColorScheme(
    primary = Color(0xFF7C6DFA), onPrimary = Color.White, primaryContainer = Color(0xFF2A2554), onPrimaryContainer = Color(0xFFDCD7FF),
    secondary = Color(0xFF22D3A5), onSecondary = Color(0xFF00382A), secondaryContainer = Color(0xFF113B31), onSecondaryContainer = Color(0xFFB4F2DE),
    tertiary = Color(0xFF5AA7FF),
    background = Color(0xFF0D1017), onBackground = Color(0xFFE6E9EF),
    surface = Color(0xFF0D1017), onSurface = Color(0xFFE6E9EF), surfaceVariant = Color(0xFF1C2230), onSurfaceVariant = Color(0xFF8A93A6),
    surfaceContainerLowest = Color(0xFF0A0D13), surfaceContainerLow = Color(0xFF10141C), surfaceContainer = Color(0xFF151A23),
    surfaceContainerHigh = Color(0xFF1C2230), surfaceContainerHighest = Color(0xFF242B38),
    outline = Color(0xFF2F3747), outlineVariant = Color(0xFF242B38),
    error = Color(0xFFF37272), onError = Color(0xFF3B0A0A), errorContainer = Color(0xFF4A1A1A), onErrorContainer = Color(0xFFFFDAD6),
)
private val RpiLight = lightColorScheme(
    primary = Color(0xFF6555F0), onPrimary = Color.White, primaryContainer = Color(0xFFE6E2FF), onPrimaryContainer = Color(0xFF21155E),
    secondary = Color(0xFF0F9F73), onSecondary = Color.White, secondaryContainer = Color(0xFFCDF3E5), onSecondaryContainer = Color(0xFF00382A),
    tertiary = Color(0xFF2F7FE0),
    background = Color(0xFFF3F4F7), onBackground = Color(0xFF151A23),
    surface = Color(0xFFF3F4F7), onSurface = Color(0xFF151A23), surfaceVariant = Color(0xFFF1F3F7), onSurfaceVariant = Color(0xFF596273),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF8F9FB), surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF1F3F7), surfaceContainerHighest = Color(0xFFE2E5EC),
    outline = Color(0xFFD3D8E2), outlineVariant = Color(0xFFE2E5EC),
    error = Color(0xFFD94848), onError = Color.White, errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

@Composable
fun RpicoreTheme(mode: ThemeMode, dynamic: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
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
