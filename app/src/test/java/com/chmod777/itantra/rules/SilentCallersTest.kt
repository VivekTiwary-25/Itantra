package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentCallersTest {
    private val callers = SilentCallers(PlanConfig.DEFAULT)

    @Test
    fun `whoever said nothing a moment ago is not waited for again`() {
        assertFalse(callers.wasSilent("a", 0))
        callers.onSilent("a", 0)
        assertTrue(callers.wasSilent("a", 30_000))
        assertFalse("a real phone may have been out of reach that time", callers.wasSilent("a", 61_000))
        callers.onSilent("a", 70_000)
        callers.onGreeted("a")
        assertFalse(callers.wasSilent("a", 71_000))
        assertFalse(callers.wasSilent(null, 71_000))
    }

    @Test
    fun `the door closes only for an own SOS among many silent phones, and never for long`() {
        repeat(3) { callers.onSilent("a$it", 0) }
        assertTrue("a few are normal", callers.doorOpen(true, 1_000))
        callers.onSilent("a3", 0)
        assertTrue("without an SOS nothing changes", callers.doorOpen(false, 1_000))
        val open = (1..60).map { callers.doorOpen(true, it * 1_000L) }
        assertFalse(open.first())
        assertEquals("eight seconds closed, four open", 60 * 4 / 12.0, open.count { it }.toDouble(), 3.0)
        assertTrue(open.windowed(9).all { nine -> nine.any { it } })
        assertTrue("open again as soon as the helper is connected", callers.doorOpen(false, 61_000))
    }
}
