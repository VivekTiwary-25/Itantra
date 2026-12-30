package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietSearchTest {
    private fun quiet(nowMs: Long, startedAtMs: Long, heardAtMs: Long?) = searchIsQuiet(nowMs, startedAtMs, heardAtMs, PlanConfig.DEFAULT)

    /** Looks once a second, as the app does. Returns when the search was started anew. */
    private fun restarts(fromMs: Long, untilMs: Long, startedAtMs: Long, heardAtMs: Long?): List<Long> {
        var started = startedAtMs
        return (fromMs..untilMs step 1_000).filter { now -> quiet(now, started, heardAtMs).also { if (it) started = now } }
    }

    @Test
    fun `a search that hears nothing for two minutes is quiet`() {
        assertFalse(quiet(119_000, 0, null))
        assertFalse(quiet(120_000, 0, null))
        assertTrue(quiet(121_000, 0, null))
        assertTrue("it heard someone once and then nobody", quiet(200_000, 0, 60_000))
    }

    @Test
    fun `it is not quiet while something is heard`() {
        assertFalse(quiet(600_000, 0, 590_000))
        assertTrue((0L..3_600_000 step 60_000).none { quiet(it + 59_000, 0, it) })
    }

    @Test
    fun `what was heard before the last start does not make it quiet at once`() {
        assertFalse(quiet(510_000, 500_000, 10_000))
        assertTrue(quiet(621_000, 500_000, 10_000))
    }

    @Test
    fun `it is not started twice within two minutes`() {
        val at = restarts(0, 600_000, startedAtMs = 0, heardAtMs = null)
        assertEquals(121_000L, at.first())
        assertTrue(at.zipWithNext().all { (a, b) -> b - a > 120_000 })
    }

    @Test
    fun `after a long sleep it is started anew once and at once`() {
        val awake = 3 * 60 * 60_000L
        assertEquals(listOf(awake), restarts(awake, awake + 120_000, startedAtMs = 0, heardAtMs = 5_000))
    }
}
