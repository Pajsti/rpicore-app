package cz.rpicore.app

import cz.rpicore.app.ui.screens.Mytail
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MytailTest {
    @Test fun warnsOnlyForRiskyChanges() {
        assertNotNull(Mytail.warning("funnel", true))
        assertNull(Mytail.warning("funnel", false))
        assertNotNull(Mytail.warning("lan", false))
        assertNull(Mytail.warning("lan", true))
    }
}
