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
}
