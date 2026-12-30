package cz.rpicore.app.ui.components

import android.content.pm.ActivityInfo
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.ui.i18n.Icon
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

/** Přiblížení obrazu: kolikrát je zvětšený a o kolik bodů displeje posunutý ze středu. */
@Stable
class Zoom {
    var scale by mutableFloatStateOf(1f); private set
    var offset by mutableStateOf(Offset.Zero); private set
    /** Poměr stran obrazu. Okraje kolem něj se po přiblížení ukazovat nemají, jen dokud se obraz do plochy vejde. */
    var aspect: Float? = null
    private var box = Size.Zero

    /** Plocha pro obraz má novou velikost (otočení telefonu). */
    fun resize(to: Size) { box = to; offset = limit(offset, scale) }

    /** Roztažení [by]krát kolem místa [at] a posun o [pan]: co je pod prsty, zůstane pod nimi. */
    fun change(by: Float, at: Offset, pan: Offset = Offset.Zero) {
        val to = (scale * by).coerceIn(1f, MAX)
        val c = at - Offset(box.width / 2, box.height / 2)
        offset = limit(c + (offset - c) * (to / scale) + pan, to)
        scale = to
    }

    /** Dvojklep: přiblížit místo [at], nebo zpět na celý obraz. */
    fun toggle(at: Offset) = change(if (scale > 1f) 1 / scale else 3f, at)

    private fun limit(o: Offset, s: Float): Offset {
        val a = aspect ?: (box.width / max(1f, box.height))
        val x = max(0f, (min(box.width, box.height * a) * s - box.width) / 2)
        val y = max(0f, (min(box.height, box.width / max(.01f, a)) * s - box.height) / 2)
        return Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
    }

    companion object { const val MAX = 8f }
}

/** Text přes obraz musí být čitelný na jakémkoli pozadí. */
val OnPicture = Color.Black.copy(alpha = .55f)

/**
 * Obraz, který se roztažením dvou prstů nebo dvojklepem přiblíží a přiblížený se dá posouvat. Dokud přiblížený není,
 * tah jedním prstem patří stránce. [over] zůstává na místě.
 */
@Composable
fun ZoomBox(zoom: Zoom, modifier: Modifier = Modifier, tapLabel: String, onTap: () -> Unit, over: @Composable BoxScope.() -> Unit = {}, picture: @Composable BoxScope.() -> Unit) {
    val tap by rememberUpdatedState(onTap)
    val label = tr(tapLabel)
    Box(modifier.background(Color.Black).clipToBounds().onSizeChanged { zoom.resize(it.toSize()) }
        .pointerInput(zoom) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var moving = false                              // drobné chvění prstu při klepnutí obraz neposouvá
                var way = Offset.Zero
                do {
                    val ev = awaitPointerEvent()
                    val pan = ev.calculatePan()
                    if (ev.changes.count { it.pressed } >= 2) moving = true
                    else if (!moving && zoom.scale > 1f) { way += pan; moving = way.getDistance() > viewConfiguration.touchSlop }
                    val at = ev.calculateCentroid(useCurrent = false)
                    if (moving && at.isSpecified) {
                        zoom.change(ev.calculateZoom(), at, pan)
                        ev.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (ev.changes.any { it.pressed })
            }
        }
        .pointerInput(zoom) { detectTapGestures(onDoubleTap = zoom::toggle) { tap() } }
        .semantics { onClick(label) { tap(); true } },
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.offset.x; translationY = zoom.offset.y
        }, contentAlignment = Alignment.Center, content = picture)
        if (zoom.scale > 1.01f) Text("${"%.1f".format(I18n.locale, zoom.scale)}×", Modifier.align(Alignment.TopCenter).padding(8.dp)
            .background(OnPicture, MaterialTheme.shapes.small).padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium)
        over()
    }
}

/** Za jak dlouho od posledního doteku se ovládání přes celý displej schová. */
private const val CONTROLS_MS = 3_500L

/**
 * Obraz přes celý displej: telefon se otočí na šířku, jeho lišty se schovají a displej nezhasne. Klepnutí do obrazu
 * (`onTap` pro [ZoomBox]) ukáže nebo schová [controls], za chvíli se schovají samy. S [hold] zůstanou. Zavírá křížek nebo Zpět.
 */
@Composable
fun FullScreen(onClose: () -> Unit, hold: Boolean = false, controls: @Composable BoxScope.() -> Unit = {}, picture: @Composable BoxScope.(onTap: () -> Unit) -> Unit) =
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val activity = LocalActivity.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.let { w ->
                w.attributes = w.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
                w.insetsController?.run {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                }
            }
            view.keepScreenOn = true
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
        var shown by remember { mutableStateOf(true) }
        var touched by remember { mutableLongStateOf(0L) }
        // kdo má v telefonu nastavený delší čas na čtení a klepnutí, má ho i tady
        val wait = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(CONTROLS_MS, containsIcons = true, containsText = true, containsControls = true) ?: CONTROLS_MS
        LaunchedEffect(shown, hold, touched) { if (shown && !hold) { delay(wait); shown = false } }
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            awaitPointerEventScope { while (true) touched = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull()?.uptimeMillis ?: touched }
        }, contentAlignment = Alignment.Center) {
            picture { shown = !shown || hold }
            AnimatedVisibility(shown || hold, enter = fadeIn(), exit = fadeOut()) {
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        IconButton(onClose, Modifier.align(Alignment.TopEnd).padding(8.dp).background(OnPicture, CircleShape)) { Icon(Icons.Default.Close, "Zavřít") }
                        controls()
                    }
                }
            }
        }
    }
