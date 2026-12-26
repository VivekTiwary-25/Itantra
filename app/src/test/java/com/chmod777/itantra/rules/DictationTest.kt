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
    fun `in another app the words go on, and the whole countdown waits for the user`() {
        val d = spoken()
        d.onAway()
        assertNull("it was already counting", d.sendsInMs(true, 3_000))
        d.onVoice(true, 10_000)
        d.onVoice(false, 12_000)
        d.onPieceStarted()
        d.onPieceHeard("quickly", emptyList(), 13_000)
        assertEquals("come home quickly", d.text)
        assertNull(d.sendsInMs(true, 90_000))
        d.onBack(100_000)
        assertEquals(5_000L, d.sendsInMs(true, 100_000))
        assertEquals(0L, d.sendsInMs(true, 105_000))
    }

    @Test
    fun `whoever comes back while still speaking is not hurried`() {
        val d = spoken()
        d.onAway()
        d.onVoice(true, 10_000)
        d.onBack(11_000)
        assertNull(d.sendsInMs(true, 60_000))
    }

    @Test
    fun `coming back does not bring back a countdown that the user has stopped`() {
        val d = spoken()
        d.onTouched()
        d.onAway()
        d.onBack(10_000)
        assertNull(d.sendsInMs(true, 60_000))
        val still = spoken()
        still.onBack(4_000)
        assertEquals("never away", 3_000L, still.sendsInMs(true, 4_000))
    }

    private fun Dictation.hear(words: String, atMs: Long = 1_000) = apply { onPieceStarted(); onPieceHeard(words, emptyList(), atMs) }

    @Test
    fun `words go in at the cursor, and the cursor stays right after them`() {
        val d = Dictation(AutoSend.OFF, "Bring my ", "to the library").hear("charger.")
        assertEquals("Bring my charger to the library", d.text)
        assertEquals("Bring my charger".length, d.cursor)
        d.hear("and laptop.")
        assertEquals("Bring my charger. and laptop to the library", d.text)
        assertEquals("Bring my charger. and laptop".length, d.cursor)
        assertEquals("before a comma no space is added", "Bring it, please", Dictation(AutoSend.OFF, "Bring", ", please").hear("it").text)
        assertEquals("Come home. Bring it.", Dictation(AutoSend.OFF, "Come home.", "").hear("Bring it.").text)
        assertEquals("मुझे पानी चाहिए", Dictation(AutoSend.OFF, "मुझे ", " चाहिए").hear("पानी").text)
    }

    @Test
    fun `selected text is replaced, and stays when nothing was said`() {
        val d = Dictation(AutoSend.OFF, "I left my ", " in the library.", replaced = "childer")
        assertEquals("I left my childer in the library.", d.text)
        assertEquals("I left my childer".length, d.cursor)
        d.hear("  ")
        assertEquals("only noise", "I left my childer in the library.", d.text)
        d.hear("Charger.")
        assertEquals("I left my charger in the library.", d.text)
        assertEquals("I left my charger".length, d.cursor)
        assertEquals("a name keeps its capital", "to Delhi now", Dictation(AutoSend.OFF, "to ", " now", replaced = "Deli").hear("Delhi.").text)
        assertEquals("yes I will", Dictation(AutoSend.OFF, "yes ", " will", replaced = "eye").hear("I").text)
    }

    @Test
    fun `after more speech the 5 seconds start again in full`() {
        val first = spoken()
        assertEquals(1_000L, first.sendsInMs(true, 6_000))
        // The user taps the microphone again, a second before it would have gone.
        val more = Dictation(AutoSend.AFTER_5, first.text)
        assertNull("nothing new was said yet", more.sendsInMs(true, 60_000))
        more.onVoice(true, 7_000)
        assertNull(more.sendsInMs(true, 30_000))
        more.onVoice(false, 30_000)
        more.onPieceStarted()
        assertNull(more.sendsInMs(true, 40_000))
        more.onPieceHeard("quickly", emptyList(), 41_000)
        assertEquals("come home quickly", more.text)
        assertEquals(5_000L, more.sendsInMs(true, 41_000))
        assertEquals(0L, more.sendsInMs(true, 46_000))
    }

    @Test
    fun `noise after typed text sends nothing`() {
        val d = Dictation(AutoSend.AFTER_5, "typed")
        d.onVoice(true, 0)
        d.onVoice(false, 1_000)
        d.hear(" ", 2_000)
        assertNull(d.sendsInMs(true, 60_000))
    }

    @Test
    fun `unsure words stay marked at the right place`() {
        val inside = Dictation(AutoSend.OFF, "go to", "by bus")
        inside.onPieceStarted()
        inside.onPieceHeard("rampur", listOf(0..5), 1_000)
        assertEquals("rampur", inside.text.substring(inside.unsure.single()))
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
