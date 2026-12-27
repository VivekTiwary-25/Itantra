package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepPatienceTest {
    private val patience = StepPatience(longMs = 15_000, shortMs = 5_000)

    @Test
    fun `a new connection gets long`() {
        assertEquals(15_000, patience.limitMs(isNew = true))
        assertEquals(15_000, patience.limitMs(isNew = false))
        patience.onDone(30)
        assertEquals("also when its first steps were quick", 15_000, patience.limitMs(isNew = true))
    }

    @Test
    fun `where writes are quick, one that hangs is given up soon`() {
        repeat(5) { patience.onDone(60) }
        assertTrue(patience.limitMs(isNew = false) < 5_500)
    }

    @Test
    fun `where writes are slow, a slower one is waited for`() {
        repeat(5) { patience.onDone(60) }
        patience.onDone(4_100)
        assertEquals(15_000, patience.limitMs(isNew = false))
        repeat(5) { patience.onDone(60) }
        assertTrue("until it is quick again", patience.limitMs(isNew = false) < 5_500)
    }
}
