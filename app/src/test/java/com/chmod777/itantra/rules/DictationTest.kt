package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationTest {
    private val config = PlanConfig.DEFAULT

    // ---- cutting speech into pieces

    /** 20 ms frames. [value] marks where each frame came from. */
    private fun SpeechCutter.feed(ms: Int, voice: Boolean, value: Short = if (voice) 1000 else 1) =
        (0 until ms / 20).mapNotNull { onFrame(ShortArray(320) { value }, voice) }

    @Test
    fun `a pause hands over what was said, and listening goes on`() {
        val cutter = SpeechCutter()
        cutter.feed(1_000, false)
        assertEquals(emptyList<Any>(), cutter.feed(2_000, true))
        val first = cutter.feed(3_000, false).single()
        assertTrue(first.last)
        assertEquals(2_000 * 16, first.samples.count { it == 1000.toShort() })
        cutter.feed(1_000, true)
        assertEquals(1_000 * 16, cutter.feed(3_000, false).single().samples.count { it == 1000.toShort() })
    }

    @Test
    fun `the moment before the first sound is kept`() {
        val cutter = SpeechCutter()
        cutter.feed(5_000, false, value = 7)
        cutter.feed(1_000, true)
        val piece = cutter.feed(3_000, false, value = 9).single()
        assertEquals((config.speechLeadMs * 16).toInt(), piece.samples.count { it == 7.toShort() })
    }

    @Test
    fun `a knock is not speech, and a short breath does not cut a sentence`() {
        val cutter = SpeechCutter()
        cutter.feed(60, true)
        assertEquals(emptyList<Any>(), cutter.feed(3_000, false))
        cutter.feed(1_000, true)
        assertEquals(emptyList<Any>(), cutter.feed(config.speechPauseMs.toInt() / 2, false))
        cutter.feed(1_000, true)
        assertEquals(1, cutter.feed(3_000, false).size)
    }

    @Test
    fun `someone who never pauses is still heard, with nothing lost`() {
        val cutter = SpeechCutter()
        val pieces = cutter.feed(60_000, true) + listOfNotNull(cutter.finish())
        assertTrue(pieces.size >= 3)
        assertEquals(60_000 * 16, pieces.sumOf { it.samples.size })
        assertNull(cutter.finish())
    }

    @Test
    fun `loudness alone tells a voice from a quiet room`() {
        val detector = LoudnessDetector()
        repeat(100) { detector.hasVoice(ShortArray(320) { i -> if (i % 2 == 0) 40 else -40 }) }
        assertEquals(false, detector.hasVoice(ShortArray(320) { i -> if (i % 2 == 0) 50 else -50 }))
        assertEquals(true, detector.hasVoice(ShortArray(320) { i -> if (i % 2 == 0) 3000 else -3000 }))
    }

    // ---- sending by itself

    private fun spoken(autoSend: AutoSend = AutoSend.AFTER_5) = Dictation(autoSend).apply {
        onVoice(true, 0)
        onVoice(false, 1_000)
        onPieceStarted()
        onPieceHeard("come home", emptyList(), 2_000)
    }

    @Test
    fun `it goes out 5 seconds after the text appeared`() {
        assertEquals(5_000L, spoken().sendsInMs(true, 2_000))
        assertEquals(1_000L, spoken().sendsInMs(true, 6_000))
        assertEquals(0L, spoken().sendsInMs(true, 60_000))
        assertEquals(10_000L, spoken(AutoSend.AFTER_10).sendsInMs(true, 2_000))
        assertNull(spoken(AutoSend.OFF).sendsInMs(true, 60_000))
    }

    @Test
    fun `talking again stops the countdown, and it starts anew afterwards`() {
        val d = spoken()
        d.onVoice(true, 4_000)
        assertNull(d.sendsInMs(true, 5_000))
        d.onVoice(false, 8_000)
        d.onPieceStarted()
        assertNull("not before the new words are there", d.sendsInMs(true, 20_000))
        d.onPieceHeard("quickly", emptyList(), 21_000)
        assertEquals("come home quickly", d.text)
        assertEquals(5_000L, d.sendsInMs(true, 21_000))
    }

    @Test
    fun `touched, typed or changed text never goes by itself, nor without a receiver`() {
        assertNull(spoken().sendsInMs(false, 60_000))
        assertNull(spoken().apply { onTouched() }.sendsInMs(true, 60_000))
        assertNull(spoken().apply { onEdited("come") }.sendsInMs(true, 60_000))
        assertNull(Dictation(AutoSend.AFTER_5).apply { onEdited("typed") }.sendsInMs(true, 60_000))
        assertNull("nothing was said", Dictation(AutoSend.AFTER_5).sendsInMs(true, 60_000))
    }

    @Test
    fun `words that come back after the user started typing do not change their text`() {
        val d = Dictation(AutoSend.AFTER_5)
        d.onPieceStarted()
        d.onEdited("typed")
        d.onPieceHeard("spoken", emptyList(), 1_000)
        assertEquals("typed", d.text)
    }

    @Test
    fun `touching the text does not throw away the last words`() {
        val d = spoken()
        d.onPieceStarted()
        d.onTouched()
        d.onPieceHeard("quickly", emptyList(), 9_000)
        assertEquals("come home quickly", d.text)
        assertNull(d.sendsInMs(true, 60_000))
    }

    @Test
    fun `whoever is chosen late still gets the whole countdown`() {
        val d = spoken()
        assertNull(d.sendsInMs(false, 60_000))
        d.onReceiverChosen(60_000)
        assertEquals(5_000L, d.sendsInMs(true, 60_000))
        assertNull("nothing was said yet", Dictation(AutoSend.AFTER_5).apply { onReceiverChosen(0) }.sendsInMs(true, 60_000))
    }

    @Test
    fun `dictation goes on after the text that was there`() {
        val d = Dictation(AutoSend.OFF, "Hello.")
        d.onPieceStarted()
        d.onPieceHeard("come home", emptyList(), 1_000)
        assertEquals("Hello. come home", d.text)
    }

    @Test
    fun `unsure words stay marked at the right place`() {
        val d = spoken()
        d.onPieceStarted()
        d.onPieceHeard(" to rampur now", listOf(4..9), 9_000)
        assertEquals("rampur", d.text.substring(d.unsure.single()))
        assertNotNull(d.sendsInMs(true, 9_000))
    }

    @Test
    fun `noise adds nothing and does not send an empty message`() {
        val d = Dictation(AutoSend.AFTER_5)
        d.onPieceStarted()
        d.onPieceHeard("  ", emptyList(), 1_000)
        assertNull(d.sendsInMs(true, 60_000))
    }
}
