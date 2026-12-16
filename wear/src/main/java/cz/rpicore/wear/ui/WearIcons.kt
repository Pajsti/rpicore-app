package cz.rpicore.wear.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Ikony z WebUI (`dashboard.html` → `ICONS`), obrysové 24×24 jako v telefonu (RpIcons). */
object WearIcons {
    val Fish: ImageVector by lazy {
        ImageVector.Builder("Fish", 24.dp, 24.dp, 24f, 24f).apply {
            listOf("M2.5 7.5l4 4.5-4 4.5",
                "M6.5 12c2.6-4.1 7.2-5.6 11.2-4.1 2 .8 3.3 2.3 3.8 4.1-.5 1.8-1.8 3.3-3.8 4.1-4 1.5-8.6 0-11.2-4.1z").forEach {
                addPath(PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
            addPath(PathParser().parsePathString("M17.3 10.4a.9.9 0 1 1 0 1.8a.9.9 0 1 1 0-1.8z").toNodes(), fill = SolidColor(Color.Black))
        }.build()
    }
}
