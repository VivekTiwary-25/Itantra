package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPlanTest {
    private class Phone(var wanted: Boolean = true, var permitted: Boolean = true, var bluetooth: Boolean = true) {
        var running = false
        fun settle(): RadioStatus {
            val status = RadioPlan.status(wanted, permitted, bluetooth)
            when (RadioPlan.action(status, running)) {
                RadioAction.START -> running = true
                RadioAction.STOP -> running = false
                RadioAction.NONE -> Unit
            }
            return status
        }
    }

    @Test
    fun `started with bluetooth off, it runs once bluetooth comes on`() {
        val phone = Phone(bluetooth = false)
        assertEquals(RadioStatus.WAITING_FOR_BLUETOOTH, phone.settle())
        assertFalse(phone.running)
        assertTrue(RadioPlan.serviceNeeded(phone.settle()))
        phone.bluetooth = true
        phone.settle()
        assertTrue(phone.running)
    }

    @Test
    fun `bluetooth off and on again restarts the radio`() {
        val phone = Phone().also { it.settle() }
        phone.bluetooth = false
        phone.settle()
        assertFalse(phone.running)
        phone.bluetooth = true
        phone.settle()
        assertTrue(phone.running)
    }

    @Test
    fun `the user's off switch wins, and permission is asked for before anything else`() {
        val phone = Phone(wanted = false)
        assertEquals(RadioStatus.OFF_BY_USER, phone.settle())
        assertFalse(RadioPlan.serviceNeeded(RadioStatus.OFF_BY_USER))
        phone.wanted = true
        phone.permitted = false
        phone.bluetooth = false
        assertEquals(RadioStatus.NEEDS_PERMISSION, phone.settle())
        assertFalse(phone.running)
    }
}
