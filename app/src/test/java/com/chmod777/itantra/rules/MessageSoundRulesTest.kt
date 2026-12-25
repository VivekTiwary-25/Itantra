package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageSoundRulesTest {
    private val rules = MessageSoundRules(PlanConfig.DEFAULT)
    private val chime = ContactAlertSettings()
    private val noon = 12 * 60
    private fun message(t: Int, who: String, settings: ContactAlertSettings = chime, serious: Boolean = false, quiet: DayWindow? = null, minute: Int = noon) =
        rules.onMessage(who, settings, serious, quiet, minute, t * 1_000L)

    @Test
    fun `one person makes one sound a minute`() {
        assertEquals(listOf(0, 60, 120), (0..150 step 5).filter { message(it, "ravi") == MessageAlert.CHIME })
    }

    @Test
    fun `after five sounds only one short vibration a minute, until it calms down`() {
        val alerts = (0 until 200 step 10).associateWith { message(it, "p$it") }
        assertEquals(listOf(0, 10, 20, 30, 40), alerts.filterValues { it == MessageAlert.CHIME }.keys.toList())
        assertEquals(listOf(50, 110, 170), alerts.filterValues { it == MessageAlert.SHORT_VIBRATION }.keys.toList())
        assertTrue(rules.inBurst)
        assertEquals(MessageAlert.CHIME, message(400, "late"))
        assertFalse(rules.inBurst)
    }

    @Test
    fun `papa rings in the middle of thirty people and uses up nobody's sound`() {
        val papa = ContactAlertSettings(priorityHours = DayWindow(0, 24 * 60))
        assertEquals(MessageAlert.PRIORITY_RING, message(0, "papa", papa))
        repeat(5) { assertEquals(MessageAlert.CHIME, message(1 + it, "p$it")) }
        repeat(20) { message(10 + it, "q$it") }
        assertEquals(MessageAlert.PRIORITY_RING, message(40, "papa", papa))
        assertEquals(MessageAlert.PRIORITY_RING, message(41, "papa", papa))
    }

    @Test
    fun `quiet hours silence everyone except priority people`() {
        val night = DayWindow(22 * 60, 7 * 60)
        val two = 2 * 60
        assertEquals(MessageAlert.SILENT, message(0, "ravi", ContactAlertSettings(ContactSound.RING), quiet = night, minute = two))
        val serious = ContactAlertSettings(ringIfSerious = true)
        assertEquals(MessageAlert.SILENT, message(1, "maa", serious, serious = false, quiet = night, minute = two))
        assertEquals(MessageAlert.PRIORITY_RING, message(2, "maa", serious, serious = true, quiet = night, minute = two))
    }

    @Test
    fun `serious words ring only for people it was switched on for`() {
        assertEquals(MessageAlert.CHIME, message(0, "ravi", serious = true))
    }

    @Test
    fun `a window may cross midnight`() {
        val night = DayWindow(22 * 60, 7 * 60)
        assertTrue(23 * 60 in night && 0 in night && 6 * 60 + 59 in night)
        assertFalse(7 * 60 in night || noon in night)
        assertFalse(noon in DayWindow(noon, noon))
    }

    @Test
    fun `a priority ring is one minute on and two off, five times, until seen`() {
        val ring = PriorityRing(PlanConfig.DEFAULT, 0)
        val on = (0..2_000).filter { ring.isRinging(it * 1_000L) }
        assertEquals(300, on.size)
        assertEquals(listOf(0, 180, 360, 540, 720), on.filter { it % 180 == 0 })
        assertFalse(ring.isOver(779_000))
        assertTrue(ring.isOver(780_000))
        val seen = PriorityRing(PlanConfig.DEFAULT, 0).also { it.seen() }
        assertFalse(seen.isRinging(1_000))
    }
}
