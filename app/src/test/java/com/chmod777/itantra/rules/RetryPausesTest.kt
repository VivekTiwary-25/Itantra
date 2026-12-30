package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPausesTest {
    private val pauses = RetryPauses(PlanConfig.DEFAULT.startPausesMs)

    /** Asks once a second, as the app does, until it may try. Returns when that was. */
    private fun nextTry(fromMs: Long): Long = generateSequence(fromMs) { it + 1_000 }.take(120).first { pauses.begin(it) }

    @Test
    fun `it fails twice and then works`() {
        assertTrue("nothing speaks against the first try", pauses.begin(0))
        pauses.failed(0)
        assertEquals(3_000L, nextTry(0))
        pauses.failed(3_000)
        assertEquals(9_000L, nextTry(3_000))
        pauses.worked()
        pauses.failed(100_000)
        assertEquals("after it worked the pauses begin anew", 103_000L, nextTry(100_000))
    }

    @Test
    fun `the pauses grow up to half a minute and stay there`() {
        var now = 0L
        val waited = List(6) {
            pauses.failed(now)
            val next = nextTry(now)
            (next - now).also { now = next }
        }
        assertEquals(listOf(3_000L, 6_000L, 12_000L, 30_000L, 30_000L, 30_000L), waited)
    }

    @Test
    fun `the pause counts from the failure and not from the start of the try`() {
        assertTrue(pauses.begin(0))
        pauses.failed(15_000)
        assertFalse(pauses.begin(17_999))
        assertTrue(pauses.begin(18_000))
    }

    @Test
    fun `a phone that cannot do it never tries again`() {
        pauses.failed(0, forGood = true)
        assertFalse(pauses.begin(3_000))
        assertFalse(pauses.begin(24 * 60 * 60_000L))
    }

    @Test
    fun `there are never two tries at the same time`() {
        assertTrue(pauses.begin(0))
        assertFalse(pauses.begin(0))
        assertFalse("however long it takes", pauses.begin(60_000))
        pauses.failed(60_000)
        assertTrue(pauses.begin(63_000))
    }

    @Test
    fun `nothing is tried after a stop`() {
        pauses.failed(0)
        pauses.stop()
        assertFalse(pauses.begin(3_000))
        assertFalse(pauses.begin(60_000))
    }

    @Test
    fun `an answer that comes after the stop changes nothing`() {
        assertTrue(pauses.begin(0))
        pauses.stop()
        pauses.failed(1_000)
        assertFalse(pauses.begin(60_000))
        pauses.worked()
        assertFalse(pauses.begin(120_000))
    }
}
