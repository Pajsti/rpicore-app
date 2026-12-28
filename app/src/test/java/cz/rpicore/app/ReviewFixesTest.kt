package cz.rpicore.app

import androidx.compose.material3.SnackbarHostState
import androidx.media3.common.C
import androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS
import cz.rpicore.app.core.data.AppSettings
import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.json.obj
import cz.rpicore.app.core.model.CamFiles
import cz.rpicore.app.core.model.MediaState
import cz.rpicore.app.core.model.PiTime
import cz.rpicore.app.service.events.Category
import cz.rpicore.app.service.events.Decision
import cz.rpicore.app.service.events.MotionPoll
import cz.rpicore.app.service.events.NotificationPolicy
import cz.rpicore.app.service.events.RpiEvent
import cz.rpicore.app.service.events.SseEventSource
import cz.rpicore.app.service.events.StatusDiff
import cz.rpicore.app.service.events.outageEvent
import cz.rpicore.app.service.media.RemotePlayer
import cz.rpicore.app.service.media.RemotePlayer.SeekAction
import cz.rpicore.app.ui.Actions
import cz.rpicore.app.ui.Saved
import cz.rpicore.app.ui.screens.ControlPump
import cz.rpicore.app.ui.screens.ImageControl
import cz.rpicore.app.ui.screens.dayLength
import cz.rpicore.app.ui.screens.dayTicks
import cz.rpicore.app.ui.screens.logRest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Opravy z code review 27. 12. 2026. */
@OptIn(ExperimentalCoroutinesApi::class)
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
        assertEquals("motion:pi:8:50", m.next(8, push = false, "pi", 50)!!.key) // bez push se hlásí podle počtu
        m.pushed() // push zpět bez jediného dotazu na počet
        assertNull(m.next(12, push = false, "pi", 60))
        assertNotNull(m.next(13, push = false, "pi", 70))
    }

    @Test fun motionIsReportedAfterTheCameraRestarted() {
        val before = StatusDiff.motion(0, 1, "pi", 1_000)!!
        val after = StatusDiff.motion(5, 1, "pi", 2_000)!! // počítá se znovu od nuly
        assertTrue(before.key != after.key)
        assertNull(StatusDiff.motion(5, 0, "pi", 2_000))
        assertTrue("3×" in StatusDiff.motion(5, 3, "pi", 2_000)!!.text)
    }

    @Test fun timesAreInTheZoneOfTheServer() {
        val now = java.time.Instant.parse("2026-12-27T12:00:00Z")
        fun offset(host: String) = PiTime.parse(RpiJson.parseToJsonElement(host).obj, now.toEpochMilli())?.rules?.getOffset(now)?.totalSeconds
        assertEquals(9 * 3600, offset("""{"tz":"Asia/Tokyo","utc_offset":0}"""))
        assertEquals(20_700, offset("""{"tz":"nesmysl","utc_offset":20700}"""))
        assertEquals(20_700, offset("""{"time":"2026-12-27 17:44:58"}""")) // starší server pásmo neposílá
        assertNull(offset("{}"))
        val phone = PiTime.zone
        try {
            PiTime.zone = java.time.ZoneId.of("Asia/Tokyo")
            assertEquals(now.toEpochMilli(), SseEventSource.isoToMs("2026-12-27T21:00:00"))
            assertEquals(now.toEpochMilli(), CamFiles.parseTime("clip_20261227_210000.mkv"))
        } finally { PiTime.zone = phone }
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

    @Test fun longQueueIsShownAroundTheSongThatPlays() {
        fun window(json: String) = RemotePlayer.queueWindow(MediaState.parse(RpiJson.parseToJsonElement(json), 0)!!)
        fun mpd(pos: Int, len: Int) = window("""{"source":"mpd","state":"play","title":"x","pos":$pos,"qlen":$len}""")
        assertEquals(RemotePlayer.QueueWindow(0, 12, 3), mpd(3, 12))
        assertEquals(RemotePlayer.QueueWindow(0, 500, 40), mpd(40, 2_000))
        val far = mpd(900, 2_000)
        assertEquals(900, far.start + far.index)   // „přehrát skladbu 251 z okna“ = 900. ve frontě
        assertEquals(500, far.size)
        assertEquals(RemotePlayer.QueueWindow(1_500, 500, 499), mpd(1_999, 2_000))
        assertEquals(RemotePlayer.QueueWindow(0, 1, 0), window("""{"source":"bluetooth","state":"play","title":"x"}"""))
    }

    @Test fun switchesAndSlidersShowWhatIsSaved() = runTest {
        val sent = mutableListOf<Int>()
        val a = Actions(this, SnackbarHostState()) {}
        val s = Saved(0)
        for (v in 1..3) a.save(s, v) { delay(100); sent += it }
        advanceUntilIdle()
        assertEquals("první a pak už jen poslední", listOf(1, 3), sent)
        assertEquals(3, s.value)
        a.save(s, 4) { throw java.io.IOException("bez spojení") }
        assertEquals(4, s.value)
        advanceUntilIdle()
        assertEquals(3, s.value)
        for (v in 5..6) a.save(s, v) { delay(100); if (it == 6) throw java.io.IOException("bez spojení") }
        advanceUntilIdle()
        assertEquals(5, s.value)
    }

    @Test fun cameraPictureGoesBackWhenItCannotBeSaved() = runTest {
        var online = true
        val pump = ControlPump(this, { _, _ -> if (!online) throw java.io.IOException("bez spojení"); emptySet() }, {})
        val c = ImageControl("brightness", 0, pump)
        c.live(10); c.save()
        advanceUntilIdle()
        assertEquals(10, c.value)
        online = false
        c.live(20); c.save(30)
        advanceUntilIdle()
        assertEquals(10, c.value)
    }

    @Test fun logGoesOnWhereItStopped() {
        val have = listOf("a", "x", "b")
        assertEquals(listOf("c", "d"), logRest(have, listOf("a", "x", "b", "c", "d")))
        assertEquals(emptyList<String>(), logRest(have, listOf("x", "b")))
        assertEquals(listOf("x", "konec"), logRest(listOf("1", "x"), listOf("1", "x", "x", "konec")))
        assertNull("mezi tím chybí řádky", logRest(have, listOf("y", "z")))
        assertNull(logRest(emptyList(), listOf("a")))
    }

    @Test fun recordingsOnTheDayTheClockChanges() {
        val zone = java.time.ZoneId.of("Europe/Prague")
        fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        fun hours(d: LocalDate) = dayTicks(d, zone, 360, start(d), start(d) + dayLength(d, zone)).map { java.time.Instant.ofEpochMilli(it).atZone(zone).hour }
        for ((day, length) in listOf(LocalDate.of(2026, 10, 25) to 25, LocalDate.of(2026, 3, 29) to 23, LocalDate.of(2026, 12, 28) to 24)) {
            assertEquals(length * 3_600_000L, dayLength(day, zone))
            assertEquals(listOf(0, 6, 12, 18, 0), hours(day))
        }
        val day = LocalDate.of(2026, 12, 28)
        assertEquals(listOf(30L, 60L, 90L), dayTicks(day, zone, 30, start(day) + 20 * 60_000, start(day) + 95 * 60_000).map { (it - start(day)) / 60_000 })
    }
}
