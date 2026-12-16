package cz.rpicore.app.service.media

import kotlin.math.roundToInt

/**
 * Převod mezi procenty hlasitosti na Pi (0–100) a dílky systémového panelu hlasitosti.
 * Jeden dílek = jeden krok z nastavení appky (např. 5 % → 20 dílků), takže co Android ukáže po stisku
 * tlačítka, je přesně to, co se pošle na Pi.
 */
class VolumeSteps(step: Int) {
    val step = step.coerceIn(1, 100)
    /** Počet dílků; poslední dílek vždy znamená 100 % (i když 100 není násobek kroku). */
    val levels = (100 + this.step - 1) / this.step

    fun toLevel(percent: Int): Int =
        if (percent >= 100) levels else (percent.coerceAtLeast(0) / step.toDouble()).roundToInt().coerceIn(0, levels)
    fun toPercent(level: Int): Int = (level.coerceIn(0, levels) * step).coerceAtMost(100)
}
