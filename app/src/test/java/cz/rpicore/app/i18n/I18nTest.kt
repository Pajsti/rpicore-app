package cz.rpicore.app.i18n

import cz.rpicore.app.core.i18n.I18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class I18nTest {
    @After fun reset() { I18n.lang = "cs" }

    @Test fun czechIsUnchanged() {
        I18n.lang = "cs"
        assertEquals("Nakrmit teď", I18n.tr("Nakrmit teď"))
    }

    @Test fun englishTranslatesWholeTextsPatternsAndPhrases() {
        I18n.lang = "en"
        assertEquals("Feed now", I18n.tr("Nakrmit teď"))
        assertEquals("Cycle 2 of 3", I18n.tr("Cyklus 2 z 3"))
        assertEquals("49 tracks", I18n.tr("49 skladeb"))
        assertEquals("  Feed now ", I18n.tr("  Nakrmit teď "))
        // data without known words stays as it is
        assertEquals("trespass coat", I18n.tr("trespass coat"))
    }

    @Test fun countsShortWordsAndQuotes() {
        I18n.lang = "en"
        assertEquals("1 track", I18n.tr("1 skladba"))
        assertEquals("2 files · 1 folder", I18n.tr("2 soubory · 1 složka"))
        assertEquals("day 1: 07:15 | day 2: —", I18n.tr("den 1: 07:15 | den 2: —"))
        assertEquals("Network: restarted", I18n.tr("Síť: restartováno"))
        assertEquals("Camera, Media, Network", I18n.tr("Kamera, Média, Síť"))
        assertEquals("The button “Door button” is on this pin", I18n.tr("Na tomhle pinu je tlačítko „Tlačítko u dveří“"))
        assertEquals("The disk is already mounted elsewhere: /mnt/Hudba", I18n.tr("Disk už je připojený jinde: /mnt/Hudba"))
        assertEquals("Feed interval (s): enter a number from 1 to 60", I18n.tr("Feed interval (s): zadej číslo od 1 do 60"))
    }

    @Test fun dataInTextsIsNotTranslated() {
        val text = "V aplikaci Spotify se objeví jako „${I18n.raw("Kamera")}“."
        assertEquals("V aplikaci Spotify se objeví jako „Kamera“.", I18n.tr(text))
        I18n.lang = "en"
        assertEquals("It shows up in the Spotify app as “Kamera”.", I18n.tr(text))
        assertEquals("Kamera", I18n.tr(I18n.raw("Kamera")))
        assertEquals("Hudba $1 – Krmítko · Feed now", I18n.tr("${I18n.raw("Hudba $1")} – ${I18n.raw("Krmítko")} · Nakrmit teď"))
        assertEquals("Kamera", I18n.tr(I18n.raw(I18n.raw("Kamera"))))
    }

    @Test fun englishSentencesAreNotHalfTranslated() {
        I18n.lang = "en"
        assertEquals("Motion – at most 1 notification per 60 s (more are merged)", I18n.tr("Pohyb – nejvýš 1 oznámení za 60 s (další se sloučí)"))
        assertEquals("Less important notifications only go to the history; motion in Away mode and errors still come through.",
            I18n.tr("Méně důležitá oznámení se jen uloží do historie; pohyb v režimu Pryč a chyby projdou."))
        assertEquals("Role by IP address; an admin IP needs no password.", I18n.tr("Role podle IP adresy; admin IP nepotřebuje heslo."))
        assertEquals("Default (permissions below)", I18n.tr("Výchozí (vybraná oprávnění níže)"))
        assertEquals("3 recordings · 12 snapshots · 2 days", I18n.tr("3 záznamů · 12 snímků · 2 dní"))
        assertEquals("It shows up in the Spotify app as “Kuchyně”.", I18n.tr("V aplikaci Spotify se objeví jako „Kuchyně“."))
        assertEquals("last frame 2.5 s ago", I18n.tr("poslední snímek před 2.5 s"))
    }
}
