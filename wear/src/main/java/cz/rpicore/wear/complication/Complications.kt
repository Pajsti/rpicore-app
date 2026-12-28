package cz.rpicore.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import cz.rpicore.wear.Glance
import cz.rpicore.wear.WatchApp
import cz.rpicore.wear.ui.fmt0
import cz.rpicore.wear.ui.fmt1
import cz.rpicore.wear.ui.fmtWhen

private fun t(s: String) = PlainComplicationText.Builder(cz.rpicore.app.core.i18n.I18n.tr(s)).build()

/** Teplota (a vlhkost) z čidla BME280 na Pi. */
class ClimateComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val c = Glance.status(WatchApp.graph)?.climate?.takeIf { it.hasData } ?: return NoDataComplicationData()
        return build(request.complicationType, c.temperature ?: return NoDataComplicationData(), c.humidity)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, 21.5, 45.0)

    private fun build(type: ComplicationType, temp: Double, hum: Double?): ComplicationData? {
        val desc = t("Teplota ${fmt1(temp)} °C")
        val tap = Glance.open(this, "climate")
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(t("${fmt1(temp)}°"), desc)
                .apply { hum?.let { setTitle(t("${fmt0(it)} %")) } }.setTapAction(tap).build()
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(temp.toFloat().coerceIn(-10f, 40f), -10f, 40f, desc)
                .setText(t("${fmt0(temp)}°")).setTapAction(tap).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
                t("${fmt1(temp)} °C" + (hum?.let { " · ${fmt0(it)} %" } ?: "")), desc).setTitle(t("Doma")).setTapAction(tap).build()
            else -> null
        }
    }
}

/** Příští krmení rybiček. */
class FeedComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val f = Glance.status(WatchApp.graph)?.feeder ?: return NoDataComplicationData()
        val txt = if (f.feeding) "krmí" else f.nextFeed?.let { it.take(19).substringAfter('T').substringAfter(' ').take(5).removePrefix("0") } ?: "ručně"
        val long = if (f.feeding) "Krmí se…" else f.nextFeed?.let { "Krmení " + fmtWhen(it) } ?: "Krmení jen ručně"
        return build(request.complicationType, txt, long)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, "18:00", "Krmení dnes 18:00")

    private fun build(type: ComplicationType, short: String, long: String): ComplicationData? {
        val tap = Glance.open(this, "feeder")
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(t(short), t(long)).setTitle(t("krmení")).setTapAction(tap).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(t(long), t(long)).setTapAction(tap).build()
            else -> null
        }
    }
}
