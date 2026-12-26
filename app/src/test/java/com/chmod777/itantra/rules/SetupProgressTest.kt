package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.SetupProgress.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupProgressTest {
    private fun steps(vararg done: String) =
        listOf("bluetooth" to true, "notifications" to true, "screen off" to true, "microphone" to false, "lock screen" to false, "maker" to false)
            .map { (id, needed) -> SetupStep(id, needed, id in done) }

    @Test
    fun `red up to the bare minimum, amber beyond it, green when everything is done`() {
        assertEquals(SetupProgress(0, Color.RED), SetupProgress.of(steps()))
        assertEquals(SetupProgress(50, Color.RED), SetupProgress.of(steps("bluetooth", "notifications", "screen off")))
        assertEquals(SetupProgress(66, Color.AMBER), SetupProgress.of(steps("bluetooth", "notifications", "screen off", "microphone")))
        assertEquals("something needed is missing", SetupProgress(83, Color.RED), SetupProgress.of(steps("bluetooth", "notifications", "microphone", "lock screen", "maker")))
        assertEquals(SetupProgress(100, Color.GREEN), SetupProgress.of(steps("bluetooth", "notifications", "screen off", "microphone", "lock screen", "maker")))
    }

    @Test
    fun `it never says 100 before everything is done`() {
        val many = List(300) { SetupStep("$it", needed = true, done = it > 0) }
        assertEquals(99, SetupProgress.of(many).percent)
    }

    @Test
    fun `the card is shown once, and again after something was taken away and completed`() {
        val card = SetupDone(said = false)
        assertFalse(card.shows(complete = false))
        assertTrue(card.shows(complete = true))
        assertTrue("until it is closed", card.shows(complete = true))
        card.seen(complete = true)
        assertFalse(card.shows(complete = true))
        assertFalse("also after the app was closed", SetupDone(card.said).shows(complete = true))
        assertFalse(card.shows(complete = false))
        card.seen(complete = false)
        assertTrue(card.shows(complete = true))
    }
}
