package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoppedNoticeTest {
    private val minute = 60_000L
    private val boot = 1_000 * minute
    private fun gap(ended: Long?, back: Long, wasOn: Boolean = true, updated: Long = 0) = StoppedNotice.gap(ended, wasOn, back, boot, updated)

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
    fun `the first start ever has nothing to tell`() = assertNull(gap(null, boot + minute))
}
