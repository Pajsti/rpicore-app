package cz.rpicore.app

import cz.rpicore.app.ui.screens.Mytail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MytailTest {
    @Test fun parsesRealStatusOutput() {
        val out = "Funnel:\nNo serve config\n\nLAN access:\nZAPNUTÝ (192.168.1.0/24)\n\nExit node:\nZAPNUTÝ\n"
        assertEquals(mapOf("funnel" to false, "lan" to true, "exit" to true), Mytail.parse(out))
    }

    @Test fun funnelOnAndRestOff() {
        val out = "Funnel:\n# Funnel on:\n#     - https://pi.example.ts.net\n\nhttps://pi.example.ts.net (Funnel on)\n|-- / proxy http://127.0.0.1:80\n\n" +
            "LAN access:\nVYPNUTÝ\n\nExit node:\nVYPNUTÝ\n"
        assertEquals(mapOf("funnel" to true, "lan" to false, "exit" to false), Mytail.parse(out))
    }

    @Test fun unknownOutputIsNull() {
        assertNull(Mytail.parse("bash: mytail: command not found"))
    }

    @Test fun warnsOnlyForRiskyChanges() {
        assertEquals(true, Mytail.warning("funnel", true) != null)
        assertNull(Mytail.warning("funnel", false))
        assertEquals(true, Mytail.warning("lan", false) != null)
        assertNull(Mytail.warning("lan", true))
    }
}
