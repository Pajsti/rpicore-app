package cz.rpicore.app.ui.components

import cz.rpicore.app.ui.i18n.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Ikony převzaté z WebUI (`dashboard.html` → `ICONS`), obrysové 24×24 jako ve webu. Barvu dodá `Icon(tint)`. */
object RpIcons {
    private fun outline(name: String, vararg paths: String, filled: List<String> = emptyList()) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach {
                addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
            filled.forEach { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.Black)) }
        }.build()

    val Fish: ImageVector by lazy {
        outline("Fish", "M2.5 7.5l4 4.5-4 4.5",
            "M6.5 12c2.6-4.1 7.2-5.6 11.2-4.1 2 .8 3.3 2.3 3.8 4.1-.5 1.8-1.8 3.3-3.8 4.1-4 1.5-8.6 0-11.2-4.1z",
            filled = listOf("M17.3 10.4a.9.9 0 1 1 0 1.8a.9.9 0 1 1 0-1.8z"))
    }
    val Activity: ImageVector by lazy { outline("Activity", "M22 12H18L15 21L9 3L6 12H2") }
    val Hex: ImageVector by lazy { outline("Hex", "M12 2l8.66 5v10L12 22l-8.66-5V7z") }
}
