package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.SosReceiving.FIRST_RESPONDER
import com.chmod777.itantra.rules.SosReceiving.NORMAL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays the part of the loudspeaker and writes down what would have been heard, second by second. */
class AlertDeskTest {
    private val desk = AlertDesk()
    private var now = 0L
    private var inCall = false
    private var dictatingSince: Long? = null
    private var playing: Sound? = null
    private val heard = mutableListOf<Pair<Long, Tone>>()
    private val shakes = mutableListOf<Long>()

    private fun step() {
        val step = desk.step(SoundArbiter.Phone(inCall, dictatingSince), now)
        if (step.stop) playing = null
        step.start?.let { playing = it; heard += now / 1_000 to it.tone }
        if (step.buzz != null) shakes += now / 1_000
    }

    private fun run(seconds: Int) = repeat(seconds) {
        step()
        // Chimes last a second, speech three.
        playing?.let { if (it.lastsMs == null && it.tone != Tone.PRIORITY && now - heard.last().first * 1_000 >= (if (it.tone == Tone.SPEECH) 3_000 else 1_000)) { desk.finished(it.id); playing = null } }
        now += 1_000
    }

    private fun sos(id: String, receiving: SosReceiving, helping: Boolean = false, onScreen: Boolean = false) = desk.onSos(id, "p$id", receiving, helping, onScreen, now)
    private fun message(id: String, person: String = "a", settings: ContactAlertSettings = ContactAlertSettings(), quiet: DayWindow? = null) =
        desk.onMessage(person, id, settings, false, quiet, 12 * 60, now)

    @Test
    fun `a test ring is a real one, and stops when it is seen`() {
        desk.testRing("test", now)
        run(200)
        assertEquals(listOf(0L to Tone.PRIORITY, 180L to Tone.PRIORITY), heard)
        desk.onPersonSeen("test")
        step()
        assertNull(playing)
        assertFalse(desk.isRingingFor("test"))
    }

    @Test
    fun `only the first ring for an SOS may come with light`() {
        val lights = ArrayList<Pair<Long, Boolean>>()
        fun ring(seconds: Int) = repeat(seconds) {
            val before = playing
            step()
            playing?.let { if (it !== before && it.tone == Tone.ALARM) lights += now / 1_000 to it.light }
            now += 1_000
        }
        sos("1", FIRST_RESPONDER)
        ring(300)
        assertEquals(listOf(0L to true, 60L to false, 240L to false), lights)
        desk.onSosListSeen()
        sos("2", FIRST_RESPONDER)
        ring(100)
        assertEquals("a new SOS after the list was seen", listOf(300L to true, 360L to false), lights.drop(3))
        desk.onSosListSeen()
        ring(60)
        sos("3", FIRST_RESPONDER, helping = true)
        ring(5)
        assertEquals("the short tone while helping", false, lights.last().second)
    }

    @Test
    fun `a first responder hears the alarm at once, after a minute, then every three until they look`() {
        sos("1", FIRST_RESPONDER)
        run(500)
        assertEquals(listOf(0L, 60L, 240L, 420L), heard.map { it.first })
        assertTrue(heard.all { it.second == Tone.ALARM })
        desk.onSosListSeen()
        run(1_000)
        assertEquals(4, heard.size)
        assertFalse(desk.hasWork)
    }

    @Test
    fun `a normal phone makes one ordinary sound`() {
        sos("1", NORMAL)
        run(1_000)
        assertEquals(listOf(0L to Tone.CHIME), heard)
    }

    @Test
    fun `nothing sounds during a call, it shakes, and it sounds afterwards if nobody looked`() {
        inCall = true
        sos("1", FIRST_RESPONDER)
        message("m")
        run(30)
        assertEquals(emptyList<Any>(), heard)
        assertEquals(listOf(0L), shakes)
        inCall = false
        run(40)
        assertEquals(listOf(30L to Tone.ALARM, 60L to Tone.CHIME), heard.take(2).sortedBy { it.first })
    }

    @Test
    fun `a call silences an alarm that is already ringing`() {
        sos("1", FIRST_RESPONDER)
        run(5)
        inCall = true
        run(1)
        assertNull(playing)
    }

    @Test
    fun `dictation holds everything, and only the responder alarm breaks in after twenty seconds`() {
        dictatingSince = 0
        sos("1", FIRST_RESPONDER)
        message("m")
        run(20)
        assertEquals(emptyList<Any>(), heard)
        run(1)
        assertEquals(listOf(20L to Tone.ALARM), heard)
    }

    @Test
    fun `an alarm interrupts reading aloud, which starts again afterwards`() {
        message("m", settings = ContactAlertSettings(ContactSound.READ_ALOUD))
        run(1)
        sos("1", FIRST_RESPONDER)
        run(40)
        assertEquals(listOf(Tone.SPEECH, Tone.ALARM, Tone.SPEECH), heard.map { it.second })
    }

    @Test
    fun `messages read aloud follow each other and none is lost`() {
        repeat(3) { desk.say("a", "m$it", now) }
        run(20)
        assertEquals(3, heard.size)
        assertFalse(desk.hasWork)
    }

    @Test
    fun `a priority person rings a minute, rests two, five times at most`() {
        val always = ContactAlertSettings(priorityHours = DayWindow(0, 24 * 60 - 1))
        desk.onMessage("a", "m", always, false, DayWindow(0, 24 * 60 - 1), 12 * 60, now)
        run(1_000)
        assertEquals(listOf(0L, 180L, 360L, 540L, 720L), heard.map { it.first })
        assertFalse(desk.hasWork)
    }

    @Test
    fun `seeing the message stops the ring`() {
        desk.onMessage("a", "m", ContactAlertSettings(ringIfSerious = true), true, null, 0, now)
        run(10)
        desk.onPersonSeen("a")
        run(300)
        assertEquals(1, heard.size)
        assertNull(playing)
    }

    @Test
    fun `quiet hours silence messages but not a first responder alarm`() {
        message("m", quiet = DayWindow(0, 24 * 60 - 1))
        run(5)
        assertEquals(emptyList<Any>(), heard)
        sos("1", FIRST_RESPONDER)
        run(1)
        assertEquals(1, heard.size)
    }

    @Test
    fun `fifty people at once are one alarm, not fifty`() {
        repeat(50) { sos("$it", FIRST_RESPONDER) }
        run(59)
        assertEquals(1, heard.size)
    }

    @Test
    fun `while helping someone a new SOS is one short tone`() {
        sos("1", FIRST_RESPONDER, helping = true)
        run(3)
        assertNull(playing)
        run(600)
        assertEquals(1, heard.size)
    }

    @Test
    fun `muting stops the alarm for an hour`() {
        sos("1", FIRST_RESPONDER)
        run(5)
        desk.muteSos(now)
        run(1)
        assertNull(playing)
        sos("2", FIRST_RESPONDER)
        run(3_500)
        assertEquals(1, heard.size)
    }

    @Test
    fun `an SOS arriving on the open list does not ring`() {
        sos("1", FIRST_RESPONDER, onScreen = true)
        run(300)
        assertEquals(emptyList<Any>(), heard)
    }

    @Test
    fun `every sound can be tried out, also the one that is already chosen`() {
        desk.preview(ContactSound.CHIME, now); run(2)
        desk.preview(ContactSound.CHIME, now); run(2)
        desk.preview(ContactSound.RING, now); run(6)
        desk.preview(ContactSound.READ_ALOUD, now); run(5)
        assertEquals(listOf(Tone.CHIME, Tone.CHIME, Tone.RING, Tone.SPEECH), heard.map { it.second })
        assertEquals("nothing goes on by itself", null, playing)
        assertEquals(emptyList<Long>(), shakes)
        desk.preview(ContactSound.VIBRATE, now); run(1)
        assertEquals(1, shakes.size)
        assertFalse(desk.hasWork)
    }

    @Test
    fun `a second tap starts the ringing again, and leaving the page ends it`() {
        desk.preview(ContactSound.RING, now); run(1)
        desk.preview(ContactSound.READ_ALOUD, now); run(1)
        assertEquals(Tone.SPEECH, playing?.tone)
        desk.stopPreview(); run(1)
        assertNull(playing)
    }

    @Test
    fun `an SOS alarm ends a preview, and a preview never covers or outlives one`() {
        desk.preview(ContactSound.RING, now); run(1)
        sos("1", FIRST_RESPONDER); run(1)
        assertEquals(Tone.ALARM, playing?.tone)
        desk.preview(ContactSound.RING, now); run(1)
        assertEquals(Tone.ALARM, playing?.tone)
        desk.onSosListSeen(); run(1)
        assertNull("the preview did not wait for its turn", playing)
    }

    @Test
    fun `a preview counts towards no limit`() {
        repeat(20) { desk.preview(ContactSound.CHIME, now); run(2) }
        heard.clear()
        assertEquals(MessageAlert.CHIME, message("m1"))
    }
}
