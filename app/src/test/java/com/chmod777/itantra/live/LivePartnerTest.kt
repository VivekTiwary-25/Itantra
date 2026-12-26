package com.chmod777.itantra.live

import org.junit.Assert.assertEquals
import org.junit.Test

class LivePartnerTest {
    private val nobody = LivePartner()

    @Test
    fun `without a connection it looks for the phone that was announced, and protects nothing`() {
        assertEquals(LivePartner("a1", null), LivePartner.next(nobody, met = false, connected = null, announced = "a1"))
        assertEquals("it changed its name", LivePartner("a2", null), LivePartner.next(LivePartner("a1", null), met = false, connected = null, announced = "a2"))
    }

    @Test
    fun `a connection that is theirs is protected, whatever they announce`() {
        assertEquals(LivePartner("b1~x", "b1~x"), LivePartner.next(LivePartner("a1", null), met = true, connected = "b1~x", announced = "a1"))
    }

    @Test
    fun `when it breaks the newest name counts`() {
        val together = LivePartner("a1", "a1")
        assertEquals("the same phone again", together, LivePartner.next(together, met = true, connected = null, announced = "a1"))
        assertEquals(LivePartner("a2", null), LivePartner.next(together, met = true, connected = null, announced = "a2"))
        assertEquals("an older app announces nothing", together, LivePartner.next(together, met = true, connected = null, announced = null))
    }

    @Test
    fun `after the session nobody is looked for`() {
        assertEquals(nobody, LivePartner.next(LivePartner("a1", "a1"), met = false, connected = null, announced = null))
    }
}
