package cz.rpicore.wear.tile

import androidx.concurrent.futures.SuspendToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import cz.rpicore.wear.MainActivity
import cz.rpicore.wear.R

/**
 * Základ dlaždic RPIcore. Tlačítko dlaždice = [load] s id; systém pak zavolá [onTileRequest] s `lastClickableId`
 * a dlaždice akci provede ([act]) a hned vykreslí nový stav. Ikony jsou společné pro všechny dlaždice.
 */
abstract class RpiTile : TileService() {
    /** Akce po klepnutí (id z [load]). Výjimky se zobrazí jako krátká hláška v dlaždici. */
    protected open suspend fun act(id: String) {}
    protected abstract suspend fun content(note: String?): LayoutElement
    protected open val freshnessMs: Long = 15 * 60_000L

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        SuspendToFutureAdapter.launchFuture {
            val click = requestParams.currentState.lastClickableId
            var note: String? = null
            if (click.isNotEmpty() && click != "refresh") {
                note = runCatching { act(click) }.exceptionOrNull()?.let { it.message ?: "Chyba" }
            }
            TileBuilders.Tile.Builder()
                .setResourcesVersion(RES)
                .setFreshnessIntervalMillis(freshnessMs)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root(content(note))))
                .build()
        }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        SuspendToFutureAdapter.launchFuture {
            ResourceBuilders.Resources.Builder().setVersion(RES).apply {
                ICONS.forEach { (id, res) ->
                    addIdToImageMapping(id, ResourceBuilders.ImageResource.Builder().setAndroidResourceByResId(
                        ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()).build())
                }
            }.build()
        }

    private fun root(inner: LayoutElement) = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand()).addContent(inner).build()

    // ---- stavebnice

    protected fun text(t: String, size: Float, color: Int = FG, bold: Boolean = false, lines: Int = 1): LayoutElement =
        LayoutElementBuilders.Text.Builder().setText(cz.rpicore.app.core.i18n.I18n.tr(t)).setMaxLines(lines)
            .setFontStyle(LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(color))
                .apply { if (bold) setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD) }.build())
            .build()

    protected fun spacer(h: Float = 6f, w: Float = 0f): LayoutElement =
        LayoutElementBuilders.Spacer.Builder().setHeight(dp(h)).setWidth(dp(w)).build()

    protected fun column(vararg items: LayoutElement?, click: ModifiersBuilders.Clickable? = null): LayoutElement =
        LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .apply { items.filterNotNull().forEach { addContent(it) } }
            .apply { click?.let { setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(it).build()) } }
            .build()

    protected fun row(vararg items: LayoutElement?, gap: Float = 6f): LayoutElement =
        LayoutElementBuilders.Row.Builder().setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER).apply {
            items.filterNotNull().forEachIndexed { i, e -> if (i > 0) addContent(spacer(0f, gap)); addContent(e) }
        }.build()

    /** Kulaté tlačítko s ikonou nebo barvou. */
    protected fun button(click: ModifiersBuilders.Clickable, icon: String? = null, size: Float = 44f, bg: Int = BTN, tint: Int = FG, desc: String = ""): LayoutElement {
        val b = LayoutElementBuilders.Box.Builder().setWidth(dp(size)).setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(click)
                .setBackground(ModifiersBuilders.Background.Builder().setColor(argb(bg))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(size / 2)).build()).build())
                .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(cz.rpicore.app.core.i18n.I18n.tr(desc)).build())
                .build())
        icon?.let {
            b.addContent(LayoutElementBuilders.Image.Builder().setResourceId(it).setWidth(dp(size * 0.5f)).setHeight(dp(size * 0.5f))
                .setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(argb(tint)).build()).build())
        }
        return b.build()
    }

    /** Široké tlačítko s textem (otevření appky apod.). */
    protected fun chip(label: String, click: ModifiersBuilders.Clickable, bg: Int = ACCENT_BG, fg: Int = FG): LayoutElement =
        LayoutElementBuilders.Box.Builder().setWidth(dp(120f)).setHeight(dp(36f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(click)
                .setBackground(ModifiersBuilders.Background.Builder().setColor(argb(bg))
                    .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(18f)).build()).build()).build())
            .addContent(text(label, 14f, fg, bold = true)).build()

    protected fun load(id: String): ModifiersBuilders.Clickable =
        ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(ActionBuilders.LoadAction.Builder().build()).build()

    protected fun open(screen: String?): ModifiersBuilders.Clickable =
        ModifiersBuilders.Clickable.Builder().setId("open:$screen").setOnClick(
            ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(MainActivity::class.java.name)
                    .apply { screen?.let { addKeyToExtraMapping(MainActivity.EXTRA_SCREEN, ActionBuilders.AndroidStringExtra.Builder().setValue(it).build()) } }
                    .build()
            ).build()
        ).build()

    protected fun error(note: String?): LayoutElement? = note?.let { text(it.take(32), 12f, ERR) }

    companion object {
        const val RES = "2"
        const val FG = 0xFFFFFFFF.toInt()
        const val MUTED = 0xFFB0BEC5.toInt()
        const val ACCENT = 0xFF4FC3F7.toInt()
        const val ACCENT_BG = 0xFF0D4F6B.toInt()
        const val BTN = 0xFF2A3338.toInt()
        const val ERR = 0xFFFF8A80.toInt()
        val ICONS = mapOf(
            "play" to R.drawable.tl_play, "pause" to R.drawable.tl_pause, "next" to R.drawable.tl_next, "prev" to R.drawable.tl_prev,
            "plus" to R.drawable.tl_plus, "minus" to R.drawable.tl_minus, "power" to R.drawable.tl_power, "refresh" to R.drawable.tl_refresh,
            "fish" to R.drawable.ic_stat_feed,
        )
    }
}
