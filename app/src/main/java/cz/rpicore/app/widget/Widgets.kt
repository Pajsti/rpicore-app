package cz.rpicore.app.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text as GlanceText
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import cz.rpicore.app.MainActivity
import cz.rpicore.app.R
import cz.rpicore.app.RpicoreApp
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.bool
import cz.rpicore.app.core.json.get
import cz.rpicore.app.core.json.int
import cz.rpicore.app.core.json.jsonObjectOf
import cz.rpicore.app.core.model.Status
import cz.rpicore.app.core.net.CleartextPolicy
import cz.rpicore.app.ui.components.Covers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// ------------------------------------------------------------------ data a pomocníci

/** Poslední známý stav serveru a kdy přišel; [fresh] = false, když se teď spojit nepodařilo. */
internal data class Shown(val status: Status?, val atMs: Long, val fresh: Boolean)

/**
 * Co widgety ukazují. Drží se to tady, ne v `provideGlance`: Glance nechává widget po překreslení ještě asi 45 s
 * naživu a `provideGlance` přitom znovu nezavolá, takže by další klepnutí nic nezměnilo.
 */
internal object WidgetData {
    val server = MutableStateFlow(Shown(null, 0, true))
    val wled = MutableStateFlow<JsonElement?>(null)

    /** Načte stav serveru, pokud se tak nestalo právě teď (widgetů může být víc najednou). */
    suspend fun load(force: Boolean = false, timeoutMs: Long = 10_000) {
        if (!force && server.value.fresh && System.currentTimeMillis() - server.value.atMs < 5_000) return
        val g = RpicoreApp.graph
        val s = withTimeoutOrNull(timeoutMs) { g.server.refresh() }
        server.update { old ->
            if (s != null) Shown(s, System.currentTimeMillis(), true) else old.copy(status = old.status ?: g.server.status.value, fresh = false)
        }
    }

    suspend fun loadWled() { wled.value = wled("GET", "/json/state") }

    /** Obal skladby z RPIcore, zmenšený, ať se vejde do limitu pro widgety. */
    suspend fun cover(file: String): Bitmap? = Covers.load(RpicoreApp.graph.client, file, 200)?.asAndroidBitmap()?.let { b ->
        val m = maxOf(b.width, b.height)
        if (m <= 400) b else Bitmap.createScaledBitmap(b, b.width * 200 / m, b.height * 200 / m, true)
    }

    private var lastPush = 0L

    /** Appka má nová data → překreslit widgety (nejvýš jednou za 30 s; právě překreslené se změní samy). */
    suspend fun push(ctx: Context) {
        val now = System.currentTimeMillis()
        server.value = Shown(RpicoreApp.graph.server.status.value ?: return, now, true)
        if (now - lastPush < 30_000) return
        lastPush = now
        updateAll(ctx)
    }

    suspend fun updateAll(ctx: Context) {
        val m = GlanceAppWidgetManager(ctx)
        for (w in listOf(ClimateWidget(), MediaWidget(), FeederWidget(), WledWidget(), OverviewWidget())) {
            if (m.getGlanceIds(w.javaClass).isNotEmpty()) runCatching { w.updateAll(ctx) }
        }
    }

    private val http by lazy {
        cz.rpicore.app.core.net.Http10.client().newBuilder().connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS).callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    /** WLED JSON API (adresa z nastavení appky, jen lokální síť). */
    suspend fun wled(method: String, path: String, body: JsonElement? = null): JsonElement? = withContext(Dispatchers.IO) {
        val base = CleartextPolicy.validateBase(RpicoreApp.graph.settings.current.wledUrl).getOrNull() ?: return@withContext null
        runCatching {
            http.newCall(Request.Builder().url(base.resolve(path)!!)
                .method(method, body?.toString()?.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                cz.rpicore.app.core.json.RpiJson.parseToJsonElement(r.body.string())
            }
        }.getOrNull()
    }
}

private val HM = DateTimeFormatter.ofPattern("H:mm")
internal fun whenStr(iso: String?): String {
    if (iso.isNullOrBlank()) return "–"
    val t = runCatching { LocalDateTime.parse(iso.take(19).replace(' ', 'T')) }.getOrNull() ?: return iso
    return when (t.toLocalDate()) {
        cz.rpicore.app.core.model.PiTime.today() -> "dnes " + t.format(HM)
        cz.rpicore.app.core.model.PiTime.today().plusDays(1) -> "zítra " + t.format(HM)
        cz.rpicore.app.core.model.PiTime.today().minusDays(1) -> "včera " + t.format(HM)
        else -> t.format(DateTimeFormatter.ofPattern("d. M. H:mm"))
    }
}
internal fun f1(v: Double?) = v?.let { String.format(I18n.locale, "%.1f", it) } ?: "–"
internal fun f0(v: Double?) = v?.let { Math.round(it).toString() } ?: "–"

internal fun openApp(ctx: Context, route: String) = actionStartActivity(
    Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))

internal val KEY = ActionParameters.Key<String>("a")

@Composable
private fun Card(onClick: androidx.glance.action.Action, content: @Composable ColumnScope.() -> Unit) {
    Column(GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(20.dp).padding(12.dp)
        .clickable(onClick), verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.Start, content = content)
}

/** Glance text in the app language (see [cz.rpicore.app.core.i18n.I18n]). */
@Composable
private fun Text(text: String, modifier: GlanceModifier = GlanceModifier, style: TextStyle = TextStyle(), maxLines: Int = Int.MAX_VALUE) =
    GlanceText(I18n.tr(text), modifier, style, maxLines)

@Composable
private fun Title(t: String) = Text(t, style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)

@Composable
private fun Big(t: String, size: Int = 30) = Text(t, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = size.sp, fontWeight = FontWeight.Bold), maxLines = 1)

@Composable
private fun Small(t: String) = Text(t, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp), maxLines = 2)

@Composable
private fun IconBtn(res: Int, desc: String, action: androidx.glance.action.Action, size: Int = 40, primary: Boolean = false) {
    Box(GlanceModifier.size(size.dp).cornerRadius((size / 2).dp)
        .background(if (primary) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer).clickable(action),
        contentAlignment = Alignment.Center) {
        Image(ImageProvider(res), I18n.tr(desc), GlanceModifier.size((size * 0.55f).dp),
            colorFilter = androidx.glance.ColorFilter.tint(if (primary) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer))
    }
}

@Composable
private fun Offline(ctx: Context, title: String) = Card(openApp(ctx, "overview")) {
    Title(title); Small("Server nedostupný – klepni pro otevření")
}

/** Poznámka místo méně důležitého řádku, když widget ukazuje starší stav; jinak null. */
private fun Shown.oldNote(): String? = if (fresh) null
    else "Bez spojení" + if (atMs > 0) " · stav z " + Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()).format(HM) else ""

// ------------------------------------------------------------------ Klima

class ClimateWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetData.load()
        provideContent { GlanceTheme { ClimateContent(context, WidgetData.server.collectAsState().value) } }
    }
}

@Composable
private fun ClimateContent(ctx: Context, s: Shown) {
    val c = s.status?.climate?.takeIf { it.hasData } ?: return Offline(ctx, "Klima")
    val wide = LocalSize.current.width >= 180.dp
    Card(openApp(ctx, "overview")) {
        Title("Doma")
        Big("${f1(c.temperature)} °C", if (wide) 34 else 28)
        Small(listOfNotNull(c.humidity?.let { "${f0(it)} %" }, c.pressureSea?.let { "${f0(it)} hPa" }).joinToString(" · "))
        s.oldNote()?.let { Small(it); return@Card }
        val h = c.spanH ?: 0.0
        if (wide && h >= 1 && c.tempMin != null && c.tempMax != null) Small("${h.toInt()} h: ${f1(c.tempMin)} – ${f1(c.tempMax)} °C")
    }
}

// ------------------------------------------------------------------ Média

class MediaWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetData.load()
        fun file(s: Shown) = s.status?.media?.let { m -> m.file?.takeIf { !m.radio && !m.isExternal } }
        val first = file(WidgetData.server.value)?.let { it to WidgetData.cover(it) }
        provideContent {
            val s = WidgetData.server.collectAsState().value
            val f = file(s)
            // Obal patří ke skladbě: při další se načte znovu a do té doby se neukazuje ten starý.
            val cover by produceState(first, f) { if (f != null && value?.first != f) value = f to WidgetData.cover(f) }
            GlanceTheme { MediaContent(context, s, cover?.takeIf { it.first == f }?.second) }
        }
    }
}

@Composable
private fun MediaContent(ctx: Context, s: Shown, cover: Bitmap?) {
    val m = s.status?.media ?: return Offline(ctx, "Média")
    val wide = LocalSize.current.width >= 220.dp
    Card(openApp(ctx, "media")) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (cover != null && wide) {
                Image(ImageProvider(cover), null, GlanceModifier.size(56.dp).cornerRadius(10.dp), contentScale = ContentScale.Crop)
                Spacer(GlanceModifier.width(10.dp))
            }
            Column(GlanceModifier.defaultWeight()) {
                Text(raw(m.title).ifBlank { if (m.active) "Bez názvu" else "Nic nehraje" },
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Small(s.oldNote() ?: listOfNotNull(raw(m.artist).ifBlank { null }, if (m.radio) "rádio" else null, m.volume?.takeIf { it >= 0 }?.let { "$it %" }).joinToString(" · "))
            }
        }
        Spacer(GlanceModifier.height(8.dp))
        Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalAlignment = Alignment.CenterVertically) {
            IconBtn(R.drawable.wg_prev, "Předchozí", actionRunCallback<MediaAction>(actionParametersOf(KEY to "prev")))
            Spacer(GlanceModifier.width(10.dp))
            IconBtn(if (m.playing) R.drawable.wg_pause else R.drawable.wg_play, "Přehrát / pauza",
                actionRunCallback<MediaAction>(actionParametersOf(KEY to "pp")), 48, primary = true)
            Spacer(GlanceModifier.width(10.dp))
            IconBtn(R.drawable.wg_next, "Další", actionRunCallback<MediaAction>(actionParametersOf(KEY to "next")))
        }
    }
}

// Na klepnutí čeká systém nejvýš 10 s, pak aplikaci ohlásí jako zaseknutou. Proto má každý krok svůj limit.

class MediaAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val g = RpicoreApp.graph
        withTimeoutOrNull(5_000) {
            runCatching {
                if (g.server.status.value == null) g.server.refresh()
                when (parameters[KEY]) {
                    "pp" -> g.media.playPause()
                    "next" -> g.media.next()
                    "prev" -> g.media.prev()
                }
                kotlinx.coroutines.delay(500)
            }
        }
        WidgetData.load(force = true, timeoutMs = 3_000)
        MediaWidget().update(context, glanceId)
    }
}

// ------------------------------------------------------------------ Krmítko

class FeederWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetData.load()
        provideContent { GlanceTheme { FeederContent(context, WidgetData.server.collectAsState().value) } }
    }
}

@Composable
private fun FeederContent(ctx: Context, s: Shown) {
    val f = s.status?.feeder ?: return Offline(ctx, "Krmítko")
    // Krmení jen v appce s potvrzením – widget by šel omylem zmáčknout.
    Card(openApp(ctx, "feeder")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(ImageProvider(R.drawable.ic_stat_feed), null, GlanceModifier.size(18.dp), colorFilter = androidx.glance.ColorFilter.tint(GlanceTheme.colors.primary))
            Spacer(GlanceModifier.width(6.dp))
            Title("Krmítko")
        }
        if (f.feeding) Big("Krmí se… ${f.progress.first}/${f.progress.second}", 20)
        else Big(f.nextFeed?.let { whenStr(it) } ?: "jen ručně", 22)
        Small(s.oldNote() ?: "naposledy " + (f.lastFeed?.let { whenStr(it.ts) + if (it.result != "ok") " ✗" else "" } ?: "–") +
            if (!f.scheduleEnabled) " · plán vypnutý" else "")
    }
}

// ------------------------------------------------------------------ WLED

class WledWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetData.loadWled()
        provideContent { GlanceTheme { WledContent(context, WidgetData.wled.collectAsState().value) } }
    }
}

private val COLORS = listOf(listOf(255, 170, 90), listOf(255, 0, 0), listOf(0, 255, 0), listOf(0, 60, 255), listOf(140, 0, 255))

@Composable
private fun WledContent(ctx: Context, st: JsonElement?) {
    val on = st["on"].bool
    val bri = st["bri"].int
    Card(openApp(ctx, "wled")) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight()) {
                Title("LED pásek")
                Small(when (on) { null -> "nedostupný"; true -> "zapnuto · ${bri?.let { it * 100 / 255 } ?: "–"} %"; false -> "vypnuto" })
            }
            IconBtn(R.drawable.wg_minus, "Méně jasu", actionRunCallback<WledAction>(actionParametersOf(KEY to "bri-")), 34)
            Spacer(GlanceModifier.width(6.dp))
            IconBtn(R.drawable.wg_power, "Zapnout / vypnout", actionRunCallback<WledAction>(actionParametersOf(KEY to "on")), 44, primary = on == true)
            Spacer(GlanceModifier.width(6.dp))
            IconBtn(R.drawable.wg_plus, "Více jasu", actionRunCallback<WledAction>(actionParametersOf(KEY to "bri+")), 34)
        }
        if (LocalSize.current.height >= 100.dp) {
            Spacer(GlanceModifier.height(8.dp))
            Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                COLORS.forEachIndexed { i, c ->
                    if (i > 0) Spacer(GlanceModifier.width(8.dp))
                    Box(GlanceModifier.size(28.dp).cornerRadius(14.dp).background(ColorProvider(Color(c[0], c[1], c[2])))
                        .clickable(actionRunCallback<WledAction>(actionParametersOf(KEY to "c:" + c.joinToString(","))))) {}
                }
            }
        }
    }
}

class WledAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val a = parameters[KEY] ?: return
        val body = when {
            a == "on" -> jsonObjectOf("on" to "t")
            a == "bri+" -> jsonObjectOf("bri" to "~40", "on" to true)
            a == "bri-" -> jsonObjectOf("bri" to "~-40")
            a.startsWith("c:") -> jsonObjectOf("on" to true, "seg" to listOf(mapOf("col" to listOf(a.removePrefix("c:").split(',').map { it.toInt() }), "fx" to 0)))
            else -> return
        }
        if (WidgetData.wled("POST", "/json/state", body) != null) WidgetData.loadWled() else WidgetData.wled.value = null
        WledWidget().update(context, glanceId)
    }
}

// ------------------------------------------------------------------ Přehled

class OverviewWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        WidgetData.load()
        provideContent { GlanceTheme { OverviewContent(context, WidgetData.server.collectAsState().value) } }
    }
}

@Composable
private fun OverviewContent(ctx: Context, shown: Shown) {
    val s = shown.status ?: return Offline(ctx, "RPIcore")
    Card(openApp(ctx, "overview")) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Title("RPIcore · ${raw(s.host.hostname)}")
            Spacer(GlanceModifier.defaultWeight())
            Image(ImageProvider(R.drawable.wg_refresh), I18n.tr("Obnovit"), GlanceModifier.size(20.dp).clickable(actionRunCallback<RefreshAction>()),
                colorFilter = androidx.glance.ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant))
        }
        s.climate?.takeIf { it.hasData }?.let { c ->
            Big("${f1(c.temperature)} °C" + (c.humidity?.let { " · ${f0(it)} %" } ?: ""), 24)
        }
        s.feeder?.let { f -> Small(if (f.feeding) "Krmí se…" else "Krmení " + (f.nextFeed?.let { whenStr(it) } ?: "jen ručně")) }
        s.media?.takeIf { it.active }?.let { m -> Small((if (m.playing) "▶ " else "❚❚ ") + raw(listOf(m.title, m.artist).filter(String::isNotBlank).joinToString(" – "))) }
        Small(shown.oldNote() ?: "CPU ${f0(s.stats.cpuPercent)} % · ${f0(s.stats.cpuTemp)} °C · RAM ${f0(s.stats.ramPercent)} %")
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetData.load(force = true, timeoutMs = 6_000)
        WidgetData.updateAll(context)
    }
}

// ------------------------------------------------------------------ přijímače

class ClimateWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = ClimateWidget() }
class MediaWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = MediaWidget() }
class FeederWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = FeederWidget() }
class WledWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = WledWidget() }
class OverviewWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = OverviewWidget() }

