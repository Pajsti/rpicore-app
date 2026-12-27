package cz.rpicore.app

import androidx.media3.common.C
import androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS
import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.Decision
import cz.rpicore.app.service.events.MotionPoll
import cz.rpicore.app.service.events.NotificationPolicy
import cz.rpicore.app.service.events.RpiEvent
import cz.rpicore.app.service.events.SseEventSource
import cz.rpicore.app.service.events.outageEvent
import cz.rpicore.app.service.media.RemotePlayer
import cz.rpicore.app.service.media.RemotePlayer.SeekAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opravy z code review 27. 12. 2026. */
class ReviewFixesTest {
    private val s = AppSettings(notificationsEnabled = true)

    @Test fun everyOutageIsReported() {
        val p = NotificationPolicy { 5_000_000 }
        assertTrue(p.decide(outageEvent(1_000, "timeout", 5_000_000), s) is Decision.Show)
        assertTrue(p.decide(outageEvent(1_000, "timeout", 5_000_000), s) is Decision.Suppress) // appka se během výpadku restartovala
        assertTrue(p.decide(outageEvent(2_000, "timeout", 5_000_000), s) is Decision.Show)
        val q = NotificationPolicy { 5_000_000 }.apply { preloadSeen(listOf("down", "down:1000")) } // klíče z historie
        assertTrue(q.decide(outageEvent(2_000, "timeout", 5_000_000), s) is Decision.Show)
    }

    @Test fun pushedMotionIsNotReportedAgain() {
        val m = MotionPoll(3)
        assertNull(m.next(4, push = false, "pi", 10)) // start služby: co se stalo předtím, dodá push
        m.pushed()
        assertNull(m.next(5, push = true, "pi", 20))
        assertNull(m.next(7, push = false, "pi", 30)) // push právě vypadl, 6 a 7 ještě ohlásil
        assertNull(m.next(7, push = false, "pi", 40))
        assertEquals("motion:pi:8", m.next(8, push = false, "pi", 50)!!.key) // bez push se hlásí podle počtu
        m.pushed() // push zpět bez jediného dotazu na počet
        assertNull(m.next(12, push = false, "pi", 60))
        assertNotNull(m.next(13, push = false, "pi", 70))
    }

    @Test fun replayedMotionIsNotReportedAgain() {
        val m = MotionPoll(null)
        m.next(1, push = false, "pi", 10); m.next(2, push = false, "pi", 1_000)
        fun motion(at: Long, cat: Category = Category.MOTION) = RpiEvent("k$at", "camera.motion", cat, true, "", "", tsMs = at)
        assertTrue(m.alreadyReported(motion(900)))
        assertFalse(m.alreadyReported(motion(1_001)))
        assertFalse(m.alreadyReported(motion(900, Category.FEEDER)))
        assertFalse(MotionPoll(null).alreadyReported(motion(900)))
    }

    @Test fun nextOnTheLastSongGoesToTheServer() {
        fun action(index: Int, cur: Int, cmd: Int, spotify: Boolean = false) = RemotePlayer.seekAction(index, cur, cmd, spotify)
        assertEquals(SeekAction.Next, action(C.INDEX_UNSET, 0, COMMAND_SEEK_TO_NEXT))
        assertEquals(SeekAction.Next, action(C.INDEX_UNSET, 4, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
        assertEquals(SeekAction.Next, action(1, 0, COMMAND_SEEK_TO_NEXT))
        assertEquals(SeekAction.None, action(C.INDEX_UNSET, 0, COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(SeekAction.InTrack, action(0, 0, COMMAND_SEEK_TO_PREVIOUS)) // první skladba znovu od začátku
        assertEquals(SeekAction.InTrack, action(2, 2, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertEquals(SeekAction.InTrack, action(0, 0, COMMAND_SEEK_TO_NEXT)) // opakování jedné skladby
        assertEquals(SeekAction.Previous, action(1, 2, COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(SeekAction.Play(5), action(5, 2, COMMAND_SEEK_TO_MEDIA_ITEM))
        assertEquals(SeekAction.Next, action(2, 1, COMMAND_SEEK_TO_NEXT, spotify = true))
        assertEquals(SeekAction.Previous, action(0, 1, COMMAND_SEEK_TO_MEDIA_ITEM, spotify = true))
    }

    @Test fun missedFeedingIsShown() {
        fun map(json: String) = SseEventSource.map(SseEventSource.SseMessage(7, "fishfeeder.missed", RpiJson.parseToJsonElement(json)), "pi", 1_000)!!
        val one = map("""{"ts":"x","event":"fishfeeder.missed","data":{"count":1,"last":"2026-12-27T07:15:00"}}""")
        assertEquals("Krmení se vynechalo", one.title)
        assertEquals("27. 12. 7:15 · krmítko v tu dobu neběželo", one.text)
        assertEquals(Triple(Category.FEEDER, true, 1_000L), Triple(one.category, one.important, one.tsMs))
        val more = map("""{"ts":"x","event":"fishfeeder.missed","data":{"count":3,"last":"2026-12-27T18:00:00"}}""")
        assertEquals("Vynechaná krmení: 3", more.title)
        assertEquals("naposledy 27. 12. 18:00 · krmítko v tu dobu neběželo", more.text)
        assertEquals("krmítko v tu dobu neběželo", map("""{"data":{"count":1}}""").text)
        try {
            I18n.lang = "en"
            assertEquals("A feeding was missed", I18n.tr(one.title))
            assertEquals("27. 12. 7:15 · the feeder wasn't running at that time", I18n.tr(one.text))
            assertEquals("Missed feedings: 3", I18n.tr(more.title))
            assertEquals("last 27. 12. 18:00 · the feeder wasn't running at that time", I18n.tr(more.text))
        } finally { I18n.lang = "cs" }
    }
}
