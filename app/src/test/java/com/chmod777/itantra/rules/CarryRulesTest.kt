package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.Carry.NOTHING
import com.chmod777.itantra.rules.Carry.NOTHING_NEW
import com.chmod777.itantra.rules.Carry.YES
import org.junit.Assert.assertEquals
import org.junit.Test

class CarryRulesTest {
    private val rules = CarryRules(PlanConfig.DEFAULT)
    private val plenty = 5_000_000_000L
    private fun at(battery: Int?, charging: Boolean = false, free: Long = plenty) = rules.decide(battery, charging, free)

    @Test
    fun `a healthy phone carries for others`() {
        assertEquals(YES, at(80))
        assertEquals("the battery could not be read", YES, at(null))
    }

    @Test
    fun `a low battery takes nothing new until it is clearly better again`() {
        assertEquals(NOTHING_NEW, at(15))
        assertEquals(NOTHING_NEW, at(18))
        assertEquals(YES, at(20))
        assertEquals("it is only between the two on the way down", YES, at(18))
    }

    @Test
    fun `charging makes a low battery harmless`() = assertEquals(YES, at(3, charging = true))

    @Test
    fun `little space takes nothing new, and very little drops what is carried, also while charging`() {
        assertEquals(NOTHING_NEW, at(80, free = 250_000_000))
        assertEquals(NOTHING, at(80, charging = true, free = 90_000_000))
    }
}
