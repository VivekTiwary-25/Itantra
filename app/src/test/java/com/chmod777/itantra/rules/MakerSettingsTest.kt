package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MakerSettingsTest {
    @Test
    fun `a page that its maker keeps for its own apps is not offered`() {
        // The Realme's list of apps that may start by themselves, as it is on realme UI 5.
        assertEquals(false, MakerSettings.canOpen(exported = true, permission = "oplus.permission.OPLUS_COMPONENT_SAFE") { false })
        assertEquals(false, MakerSettings.canOpen(exported = false, permission = null) { true })
        assertEquals(true, MakerSettings.canOpen(exported = true, permission = null) { false })
        assertEquals(true, MakerSettings.canOpen(exported = true, permission = "x") { it == "x" })
    }

    @Test
    fun `the makers that stop apps have short steps, whatever the letters`() {
        for (maker in listOf("realme", "OPPO", "OnePlus", "vivo", "Xiaomi", "POCO", "samsung", "HUAWEI")) {
            val guides = MakerSettings.guides(maker)
            assertTrue(maker, guides.isNotEmpty())
            for (guide in guides) {
                assertTrue("$maker starts with the button on the card", guide.steps.first().startsWith("Tap OPEN"))
                assertTrue(maker, guide.steps.size in 2..4 && guide.steps.all { it.length <= 70 })
            }
        }
        assertTrue(MakerSettings.guides("Google").isEmpty())
    }

    @Test
    fun `on vivo the battery page is one tap before the list that stopped iTantra`() {
        val (running, starting) = MakerSettings.guides("vivo")
        assertEquals(MakerSettings.Start.BATTERY, running.start)
        assertTrue(running.steps.first().contains("Background power consumption management"))
        assertTrue(running.steps.last().contains("Don't restrict"))
        assertTrue(starting.steps.any { it.contains("Special app access") && it.contains("Autostart") })
    }
}
