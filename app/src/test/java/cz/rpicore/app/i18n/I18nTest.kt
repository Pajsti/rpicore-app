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
}
