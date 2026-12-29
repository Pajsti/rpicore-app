package cz.rpicore.app

import cz.rpicore.app.core.i18n.I18n
import cz.rpicore.app.core.json.RpiJson
import cz.rpicore.app.core.model.RuleCommands
import cz.rpicore.app.core.model.RuleCommands.Kind.ACTION
import cz.rpicore.app.core.model.RuleCommands.Kind.CONDITION
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RulesTest {
    @After fun reset() { I18n.lang = "cs" }

    private val c = RuleCommands.parse(RpiJson.parseToJsonElement("""{"conditions":[
        {"group":"Čas","cmd":"time:{7:00}","name":"V určitý čas","say":"je %s"},
        {"group":"Čas","cmd":"day:mon-fri","name":"Je všední den"},
        {"group":"Čas","cmd":"day:{mon,wed,fri}","name":"Je jeden z vybraných dní","say":"je %s"},
        {"group":"Kamera","cmd":"event:camera.motion","name":"Kamera zachytí pohyb"},
        {"group":"Kamera","cmd":"camera:away","name":"Kamera je v režimu Pryč","say":"je kamera v režimu Pryč"},
        {"group":"Piny a tlačítka","cmd":"gpio:{22}:HIGH","name":"Na pinu je napětí (HIGH)","say":"na pinu %s je HIGH"},
        {"group":"Systém","cmd":"event:{moje}","name":"Přijde vlastní událost","say":"přijde událost %s"}],
      "actions":[
        {"group":"Kamera","cmd":"camera:away","name":"Přepnout kameru na Pryč"},
        {"group":"Kamera","cmd":"camera:clip","name":"Uložit klip"},
        {"group":"Kamera","cmd":"camera:clip:{60}","name":"Uložit klip dlouhý tolik sekund","say":"uložit klip dlouhý %s s"},
        {"group":"Hudba","cmd":"module:media:play_radio:Evropa 2","name":"Pustit rádio %s","value":"Evropa 2"}]}"""))

    private fun texts(kind: RuleCommands.Kind, q: String) = c.match(kind, q).map { it.text }

    @Test fun exampleIsTheOnlyPartToReplace() {
        val clip = c.actions[2]
        assertEquals("camera:clip:60", clip.text)
        assertEquals("60", clip.text.substring(clip.example!!))
        assertEquals("22", c.conditions[5].let { it.text.substring(it.example!!) })
        assertNull(c.actions[1].example)
    }

    @Test fun rulesReadAsSentences() {
        assertEquals("Když je 6:45 a je všední den → uložit klip dlouhý 20 s, přepnout kameru na Pryč",
            c.sentence(listOf("time:6:45", "day:mon-fri"), listOf("camera:clip:20", "camera:away"), any = false))
        assertEquals("Když kamera zachytí pohyb nebo na pinu 5 je HIGH → pustit rádio Evropa 2",
            c.sentence(listOf("event:camera.motion", "gpio:5:HIGH"), listOf("module:media:play_radio:Evropa 2"), any = true))
        assertEquals("Když přijde událost x.y → nesmysl:1", c.sentence(listOf("event:x.y"), listOf("nesmysl:1"), any = false))
        assertEquals("je po, st–pá", c.say(CONDITION, "day:mon,wed-fri"))
    }

    @Test fun theSameCommandCanBeAConditionAndAnAction() {
        assertEquals("je kamera v režimu Pryč", c.say(CONDITION, "camera:away"))
        assertEquals("přepnout kameru na Pryč", c.say(ACTION, "camera:away"))
        assertNull(c.say(ACTION, "event:camera.motion"))
    }

    @Test fun suggestionsNeedAllTheWordsWithoutAccents() {
        assertEquals(listOf("camera:away"), texts(CONDITION, "kamera pryc"))
        assertEquals(listOf("event:camera.motion"), texts(CONDITION, "POHYB"))
        assertEquals("camera:clip", texts(ACTION, "camera:clip").first())
        // the ones that begin with the typed text are first, then words that begin with it
        assertEquals(listOf("camera:away", "event:camera.motion"), texts(CONDITION, "cam"))
        assertEquals(emptyList<String>(), texts(CONDITION, "večer"))
        assertEquals(c.conditions.size, c.match(CONDITION, " ").size)
    }

    @Test fun inEnglishTheListAndTheSentencesAreEnglish() {
        I18n.lang = "en"
        assertEquals("When the camera sees motion and it's a weekday → save a clip 20 s long",
            c.sentence(listOf("event:camera.motion", "day:mon-fri"), listOf("camera:clip:20"), any = false))
        assertEquals("Play the radio Evropa 2", c.actions[3].title)
        assertEquals(listOf("event:camera.motion"), texts(CONDITION, "motion"))
        assertEquals("it's Mon, Wed–Fri", c.say(CONDITION, "day:mon,wed-fri"))
    }

    @Test fun anOlderServerHasNoList() {
        val none = RuleCommands.parse(null)
        assertEquals("Když time:7:00 → camera:away", none.sentence(listOf("time:7:00"), listOf("camera:away"), any = false))
        assertEquals(emptyList<RuleCommands.Item>(), none.match(ACTION, "cam"))
    }
}
