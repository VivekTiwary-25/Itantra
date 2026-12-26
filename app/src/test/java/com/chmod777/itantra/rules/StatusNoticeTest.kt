package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatusNoticeTest {
    @Test
    fun `a swipe is respected, unless the user wants to be kept informed`() {
        assertNull(StatusNotice.backAfterMs(keepInformed = false, microphoneOpen = false))
        assertEquals(120_000L, StatusNotice.backAfterMs(keepInformed = true, microphoneOpen = false))
    }

    @Test
    fun `an open microphone is never without its notification`() {
        assertEquals(0L, StatusNotice.backAfterMs(keepInformed = false, microphoneOpen = true))
        assertEquals(0L, StatusNotice.backAfterMs(keepInformed = true, microphoneOpen = true))
    }
}
