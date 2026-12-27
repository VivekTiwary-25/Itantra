package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoppedNoticeTest {
    private val minute = 60_000L
    private val boot = 1_000 * minute
    private fun gap(ended: Long?, back: Long, wasOn: Boolean = true, updated: Long = 0, lastUp: Long = 0) = StoppedNotice.gap(ended, wasOn, lastUp, back, boot, updated)

    @Test
    fun `the vivo stopped iTantra and somebody opened it nine minutes later`() {
        val ended = boot + 60 * minute
        assertEquals(StoppedNotice.Gap(ended, ended + 9 * minute), gap(ended, ended + 9 * minute))
    }

    @Test
    fun `it is not said when Android brought iTantra back by itself`() = assertNull(gap(boot + 60 * minute, boot + 60 * minute + 4_000))

    @Test
    fun `it is not said when iTantra was switched off`() = assertNull(gap(boot + 60 * minute, boot + 90 * minute, wasOn = false))

    @Test
    fun `a restart or an update of iTantra is no reason either`() {
        assertNull(gap(boot - 5 * minute, boot + 3 * minute))
        val ended = boot + 60 * minute
        assertNull(gap(ended, ended + 20 * minute, updated = ended + 2_000))
        assertNull(gap(ended, ended + 20 * minute, updated = ended - 2_000))
        // An update of last week changes nothing.
        assertEquals(ended, gap(ended, ended + 20 * minute, updated = ended - 9_000 * minute)?.fromMs)
    }

    @Test
    fun `it is not said for the process that ended when the data was cleared`() {
        val cleared = boot + 60 * minute
        // iTantra was opened a minute later, and Android has no note of how that process ended.
        assertNull(gap(cleared, cleared + 9 * minute, lastUp = cleared + minute))
        assertEquals(cleared, gap(cleared, cleared + 9 * minute, lastUp = cleared - minute)?.fromMs)
    }

    @Test
    fun `the first start ever has nothing to tell`() = assertNull(gap(null, boot + minute))
}
