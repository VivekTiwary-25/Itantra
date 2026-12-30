package speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SecondTryTest {
    private val rate = 16_000

    /** Loudness as in 16 bit sound. */
    private fun sound(seconds: Double, at: (Double) -> Double) = FloatArray((seconds * rate).toInt()) { (at(it.toDouble() / rate) / 32_768).toFloat() }
    private fun hiss(loud: Double) = java.util.Random(1).let { r -> { _: Double -> r.nextGaussian() * loud } }
    private fun tone(hz: Double, loud: Double) = { t: Double -> sin(2 * PI * hz * t) * loud }

    /** Four syllables a second, with a pause in the time of [pause], in a room with a little noise. */
    private fun speech(seconds: Double, loud: Double, pause: ClosedFloatingPointRange<Double> = 9.0..9.0, noise: Double = 10.0): FloatArray {
        val room = hiss(noise)
        val voice = tone(160.0, loud)
        return sound(seconds) { t -> room(t) + if (t in pause) 0.0 else voice(t) * sin(PI * 4 * t).let { it * it } }
    }

    private class Heard(val text: String, val sounds: List<FloatArray>, val second: SecondTry)

    /** The model gives [answers] one after the other. Hearing takes 100 ms each time. */
    private fun hear(sounds: List<FloatArray>, language: String = "hi", vararg answers: String): Heard {
        var now = 0L
        val heard = ArrayList<FloatArray>()
        val second = SecondTry(language, rate) { now }
        val text = sounds.map { sound -> second.hear(sound) { now += 100; heard += it; answers[heard.size - 1] } }
        return Heard(text.joinToString("|"), heard, second)
    }

    private fun assertNoSecondTry(sound: FloatArray) {
        val heard = hear(listOf(sound), "hi", "")
        assertEquals("", heard.text)
        assertEquals(1, heard.sounds.size)
        assertTrue(heard.second.silent)
        assertFalse(heard.second.tried)
        assertFalse(heard.second.success)
    }

    @Test fun `it is cut in the pause and not in a word`() {
        val at = SecondTry.cut(speech(4.0, 3_000.0, pause = 2.5..2.75), rate) / rate.toDouble()
        assertTrue("cut at $at s", at in 2.5..2.75)
    }

    @Test fun `a pause near the start or the end is not the middle`() {
        val sound = speech(4.0, 3_000.0, pause = 0.1..0.6)
        assertTrue(SecondTry.cut(sound, rate) in sound.size / 4..sound.size * 3 / 4)
    }

    @Test fun `both halves are joined, and nothing is lost between them`() {
        val sound = speech(4.0, 3_000.0)
        val heard = hear(listOf(sound), "hi", " ", " come ", "home ")
        assertEquals("come home", heard.text)
        assertEquals(3, heard.sounds.size)
        assertArrayEquals(sound, heard.sounds[1] + heard.sounds[2], 0f)
        assertTrue(heard.second.tried && heard.second.success)
        assertEquals("only the second try is counted", 200L, heard.second.tookMs)
    }

    @Test fun `one half may stay empty`() {
        assertEquals("home", hear(listOf(speech(4.0, 3_000.0)), "hi", "", "", "home").text)
        assertEquals("come", hear(listOf(speech(4.0, 3_000.0)), "hi", "", "come", " ").text)
    }

    @Test fun `when both halves stay empty it is not tried again`() {
        val heard = hear(listOf(speech(4.0, 3_000.0)), "hi", "", "", "")
        assertEquals("", heard.text)
        assertEquals(3, heard.sounds.size)
        assertTrue(heard.second.tried)
        assertFalse(heard.second.success)
    }

    @Test fun `a long recording has one second try for all its pieces`() {
        val piece = speech(4.0, 3_000.0)
        val heard = hear(listOf(piece, piece, piece), "hi", "one", "", "two", "three", "")
        assertEquals("one|two three|", heard.text)
        assertEquals(5, heard.sounds.size)
        assertTrue("the third piece does not undo it", heard.second.success)
    }

    @Test fun `a piece of silence does not use up the second try`() {
        val heard = hear(listOf(FloatArray(rate * 4), speech(4.0, 3_000.0)), "hi", "", "", "come", "home")
        assertEquals("|come home", heard.text)
        assertTrue(heard.second.tried)
    }

    @Test fun `text is never heard twice`() {
        val heard = hear(listOf(speech(4.0, 3_000.0)), "hi", "come home")
        assertEquals("come home", heard.text)
        assertEquals(1, heard.sounds.size)
        assertFalse(heard.second.silent)
    }

    @Test fun `English is never heard twice`() {
        val heard = hear(listOf(speech(4.0, 3_000.0)), "en", "")
        assertEquals(1, heard.sounds.size)
        assertFalse(heard.second.silent)
    }

    @Test fun `loud and quiet speech count, also in a noisy room`() {
        assertTrue(SecondTry.hasSpeech(speech(4.0, 10_000.0), rate))
        assertTrue(SecondTry.hasSpeech(speech(4.0, 3_000.0), rate))
        assertTrue(SecondTry.hasSpeech(speech(4.0, 300.0), rate))
        assertTrue(SecondTry.hasSpeech(speech(4.0, 3_000.0, noise = 200.0), rate))
    }

    @Test fun `one short word in a long silence counts`() = assertTrue(SecondTry.hasSpeech(speech(6.0, 3_000.0, pause = 0.75..6.0), rate))

    @Test fun `a recording that starts in the middle of speech counts`() {
        val sound = speech(4.0, 3_000.0)
        assertTrue(SecondTry.hasSpeech(sound.copyOfRange(rate / 8, sound.size), rate))
    }

    @Test fun `silence, hiss and hum do not count`() {
        assertNoSecondTry(FloatArray(rate * 4))
        for (loud in listOf(20.0, 200.0, 1_000.0, 5_000.0)) {
            assertNoSecondTry(sound(4.0, hiss(loud)))
            assertNoSecondTry(sound(4.0, tone(50.0, loud)))
            assertNoSecondTry(sound(4.0, tone(120.0, loud)))
        }
    }

    @Test fun `a hiss that begins suddenly or slowly does not count`() {
        val room = hiss(1_000.0)
        assertNoSecondTry(sound(4.0) { t -> if (t < 1.01) 0.0 else room(t) })
        assertNoSecondTry(sound(4.0) { t -> room(t) * (0.02 + t / 4) })
    }

    @Test fun `one knock does not count`() {
        val room = hiss(10.0)
        assertNoSecondTry(sound(4.0) { t -> room(t) + if (t < 2) 0.0 else sin(2 * PI * 200 * t) * 15_000 * exp(-(t - 2) / 0.05) })
    }

    @Test fun `a very short sound is not cut in two`() {
        val short = speech(1.1, 3_000.0)
        assertTrue(SecondTry.hasSpeech(short, rate))
        assertNoSecondTry(short)
    }
}
