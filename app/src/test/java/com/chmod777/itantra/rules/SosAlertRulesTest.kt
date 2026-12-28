package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.SosReceiving.FIRST_RESPONDER
import com.chmod777.itantra.rules.SosReceiving.NORMAL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SosAlertRulesTest {
    private val rules = SosAlertRules(PlanConfig.DEFAULT)
    private var next = 0
    private fun sos(t: Int, who: String = "p${next}", mode: SosReceiving = NORMAL, helping: Boolean = false, id: String = "s${next++}") =
        rules.onSos(id, who, mode, helping, t * 1_000L)

    /** Seconds at which a first responder's phone rings, when nobody looks. */
    private fun rings(until: Int, arrivals: Set<Int> = emptySet(), seenAt: Set<Int> = emptySet()) = (0..until).filter { t ->
        if (t in seenAt) rules.onSeen()
        val now = if (t in arrivals) sos(t, mode = FIRST_RESPONDER) else SosSound.SILENT
        val later = rules.tick(t * 1_000L)
        now == SosSound.ALARM || later == SosSound.ALARM
    }

    @Test
    fun `a normal phone makes at most one sound a minute and three in fifteen minutes`() {
        val sounded = (0 until 1_000).filter { sos(it) == SosSound.NOTIFICATION }
        assertEquals(listOf(0, 60, 120, 900, 960), sounded)
    }

    @Test
    fun `one SOS sounds once, and the same person stays silent for five minutes`() {
        assertEquals(SosSound.NOTIFICATION, sos(0, "ravi", id = "a"))
        assertEquals(SosSound.SILENT, sos(100, "ravi", id = "a"))
        assertEquals(SosSound.SILENT, sos(299, "ravi", id = "b"))
        assertEquals(SosSound.NOTIFICATION, sos(300, "ravi", id = "c"))
    }

    @Test
    fun `someone who asks every four minutes is heard again`() {
        val sounded = (0..24 step 4).filter { sos(it * 60, "ravi") == SosSound.NOTIFICATION }
        assertEquals(listOf(0, 8, 16, 24), sounded)
    }

    @Test
    fun `an SOS that made no sound does not make the next one silent`() {
        assertEquals(SosSound.NOTIFICATION, sos(0, "asha"))
        assertEquals("the minute between two sounds", SosSound.SILENT, sos(30, "ravi"))
        assertEquals(SosSound.NOTIFICATION, sos(70, "ravi"))
    }

    @Test
    fun `off is silent, and mute all lasts an hour`() {
        assertEquals(SosSound.SILENT, sos(0, mode = SosReceiving.OFF))
        rules.muteAll(0)
        assertEquals(SosSound.SILENT, sos(3_599, mode = FIRST_RESPONDER))
        assertEquals(SosSound.ALARM, sos(3_600, mode = FIRST_RESPONDER))
    }

    @Test
    fun `a first responder's alarm repeats after one minute, then every three, for fifteen`() {
        assertEquals(listOf(0, 60, 240, 420, 600, 780), rings(2_000, arrivals = setOf(0)))
    }

    @Test
    fun `the alarm and the short tone share one loud sound a minute`() {
        assertEquals(SosSound.ALARM, sos(0, mode = FIRST_RESPONDER))
        rules.onSeen()
        assertEquals(SosSound.SILENT, sos(5, mode = FIRST_RESPONDER, helping = true))
        assertEquals(SosSound.SHORT_TONE, sos(60, mode = FIRST_RESPONDER, helping = true))
        assertEquals("the other way round it waits", SosSound.SILENT, sos(70, mode = FIRST_RESPONDER))
        assertEquals(SosSound.SILENT, rules.tick(119_000))
        assertEquals(SosSound.ALARM, rules.tick(120_000))
    }

    @Test
    fun `fifty people are one alarm, and seeing it stops it`() {
        assertEquals(listOf(0, 60), rings(1_000, arrivals = (0 until 50).toSet(), seenAt = setOf(70)))
    }

    @Test
    fun `new people after the list was seen ring again, at most once a minute`() {
        val seconds = rings(200, arrivals = setOf(0, 20, 25, 90), seenAt = setOf(10, 65, 125))
        assertEquals(listOf(0, 60, 120), seconds)
    }

    @Test
    fun `while already helping, one short tone a minute and no repeat`() {
        assertEquals(SosSound.SHORT_TONE, sos(0, mode = FIRST_RESPONDER, helping = true))
        assertEquals(SosSound.SILENT, sos(30, mode = FIRST_RESPONDER, helping = true))
        assertEquals(SosSound.SHORT_TONE, sos(60, mode = FIRST_RESPONDER, helping = true))
        assertTrue((61..400).all { rules.tick(it * 1_000L) == SosSound.SILENT })
    }

    @Test
    fun `a phone that slept through several repeats rings once, not several times`() {
        sos(0, mode = FIRST_RESPONDER)
        assertEquals(SosSound.ALARM, rules.tick(500_000))
        assertEquals(SosSound.SILENT, rules.tick(501_000))
    }

    // --- The phone is switched off and on. Its own clock starts at zero again, the clock on the wall goes on.

    private val wallAtZero = 1_800_000_000_000L
    /** Switched off at second [off], and [awayS] later on again. Gives the rules of the new start, and its first second on the clock that the old one used. */
    private fun restarted(before: SosAlertRules, off: Int, awayS: Int = 60, wallMovedS: Long = 0): SosAlertRules {
        val saved = before.memory(off * 1_000L, wallAtZero + off * 1_000L)
        return SosAlertRules(PlanConfig.DEFAULT).also { it.recall(saved, 5_000, wallAtZero + (off + awayS + wallMovedS) * 1_000L) }
    }

    @Test
    fun `an SOS that made its sound makes no other one after a restart`() {
        listOf("a", "b", "c").forEachIndexed { i, id -> assertEquals(SosSound.NOTIFICATION, sos(i * 60, "p$id", id = id)) }
        val after = restarted(rules, off = 130)
        for (id in listOf("a", "b", "c")) assertEquals(id, SosSound.SILENT, after.onSos(id, "p$id", NORMAL, false, 6_000))
        assertEquals("three in fifteen minutes", SosSound.SILENT, after.onSos("d", "pd", NORMAL, false, 6_000))
        // The first of the three was 190 seconds before the new start.
        assertEquals(SosSound.SILENT, after.onSos("e", "pe", NORMAL, false, 5_000 + (900 - 191) * 1_000L))
        assertEquals(SosSound.NOTIFICATION, after.onSos("f", "pf", NORMAL, false, 5_000 + (900 - 190) * 1_000L))
    }

    @Test
    fun `the five minutes for one person go on over a restart`() {
        sos(0, "ravi", id = "a")
        val after = restarted(rules, off = 100, awayS = 60)
        assertEquals(SosSound.SILENT, after.onSos("b", "ravi", NORMAL, false, 5_000 + 139_000))
        assertEquals(SosSound.NOTIFICATION, after.onSos("c", "ravi", NORMAL, false, 5_000 + 140_000))
    }

    @Test
    fun `mute all goes on over a restart, and never longer than its hour`() {
        rules.muteAll(0)
        assertTrue(restarted(rules, off = 60).isMuted(5_000 + 3_479_000))
        assertEquals(false, restarted(rules, off = 60).isMuted(5_000 + 3_480_000))
        assertEquals("the clock on the wall was set back", false, restarted(rules, off = 60, wallMovedS = -900_000).isMuted(5_000 + 3_600_000))
    }

    @Test
    fun `an alarm that nobody has seen goes on after a restart, as if the phone had slept`() {
        assertEquals(SosSound.ALARM, sos(0, "ravi", FIRST_RESPONDER, id = "a"))
        val after = restarted(rules, off = 30, awayS = 60)
        assertEquals(SosSound.SILENT, after.onSos("a", "ravi", FIRST_RESPONDER, false, 5_000))
        // Its second ring was due while the phone was off. Then again at 240, 420, 600 and 780 seconds.
        val rang = (0..1_000).filter { after.tick(5_000 + it * 1_000L) == SosSound.ALARM }
        assertEquals(listOf(0, 150, 330, 510, 690), rang)
    }

    @Test
    fun `an alarm that was seen stays silent after a restart`() {
        sos(0, "ravi", FIRST_RESPONDER, id = "a")
        rules.onSeen()
        val after = restarted(rules, off = 30)
        assertEquals(SosSound.SILENT, after.onSos("a", "ravi", FIRST_RESPONDER, false, 5_000))
        assertTrue((0..1_000).all { after.tick(5_000 + it * 1_000L) == SosSound.SILENT })
    }

    @Test
    fun `a memory that is damaged or missing stops nothing`() {
        for (text in listOf("", "known", "person x y\n\u0000sound\nmuted -", "sound 99999999999999999999")) {
            val fresh = SosAlertRules(PlanConfig.DEFAULT).also { it.recall(text, 5_000, wallAtZero) }
            assertEquals(text, SosSound.NOTIFICATION, fresh.onSos("a", "ravi", NORMAL, false, 6_000))
        }
    }

    @Test
    fun `what is remembered does not grow for ever`() {
        repeat(5_000) { sos(it) }
        assertTrue(rules.memory(5_000_000, wallAtZero).lines().size < 700)
    }

    @Test
    fun `it says when there is something new to keep`() {
        assertEquals(false, rules.takeChanged())
        sos(0, id = "a")
        assertEquals(true, rules.takeChanged())
        sos(1, id = "a")
        assertEquals(SosSound.SILENT, rules.tick(2_000))
        assertEquals(false, rules.takeChanged())
        rules.muteAll(3_000)
        assertEquals(true, rules.takeChanged())
    }
}
