package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.LinkSlots.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkSlotsTest {
    private val config = PlanConfig.DEFAULT
    private val slots = LinkSlots(config)
    private fun ordinary(i: Int, openMs: Long = 100_000) = LinkSlot("m$i", sos = false, keep = false, openForMs = openMs)
    private fun asked(i: Int, openMs: Long = 100_000) = LinkSlot("s$i", sos = true, keep = false, openForMs = openMs)
    private fun accepted(i: Int) = LinkSlot("k$i", sos = true, keep = true, openForMs = 900_000)

    @Test
    fun `messages use five places and leave the sixth free`() {
        assertEquals(Decision.Open, slots.forMessages(List(4) { ordinary(it) }, sosNearby = false))
        assertEquals(Decision.Wait, slots.forMessages(List(5) { ordinary(it) }, sosNearby = false))
        assertEquals(Decision.Open, slots.forSos(List(5) { ordinary(it) }))
    }

    @Test
    fun `with an SOS nearby messages get two places`() {
        assertEquals(Decision.Open, slots.forMessages(List(1) { ordinary(it) }, sosNearby = true))
        assertEquals(Decision.Wait, slots.forMessages(List(2) { ordinary(it) }, sosNearby = true))
        assertEquals(listOf("m4", "m3", "m2"), slots.toDrop(List(5) { ordinary(it, 60_000L + it) }, sosNearby = true, othersWaiting = false))
    }

    @Test
    fun `an SOS takes the place of a message first, then of a phone that was already asked`() {
        assertEquals(Decision.OpenAfterDropping("m1"), slots.forSos(List(5) { asked(it) } + ordinary(1)))
        assertEquals(Decision.OpenAfterDropping("s5"), slots.forSos(List(6) { asked(it, 50_000L + it) }))
        assertEquals("nobody is cut off before the SOS got there", Decision.Wait, slots.forSos(List(6) { asked(it, 500) }))
    }

    @Test
    fun `an accepted SOS is never dropped`() {
        assertEquals(Decision.Wait, slots.forSos(List(6) { accepted(it) }))
        assertEquals(emptyList<String>(), slots.toDrop(List(6) { accepted(it) }, sosNearby = true, othersWaiting = true))
    }

    @Test
    fun `a phone that is still saying hello is not cut off, but only for a moment`() {
        fun hello(openMs: Long) = LinkSlot("h", sos = false, keep = false, openForMs = openMs, greeting = true)
        val rest = List(5) { accepted(it) }
        assertEquals("it may be the helper who comes back", Decision.Wait, slots.forSos(rest + hello(300)))
        assertEquals(emptyList<String>(), slots.toDrop(rest + hello(300), sosNearby = true, othersWaiting = true, sosWaiting = true))
        assertEquals("another one makes way instead", listOf("m1"), slots.toDrop(rest.take(4) + ordinary(1, 200) + hello(300), sosNearby = true, othersWaiting = false, sosWaiting = true))
        assertEquals("a silent phone does not hold a place", Decision.OpenAfterDropping("h"), slots.forSos(rest + hello(5_000)))
        assertEquals("once it is known it counts like the others", Decision.OpenAfterDropping("h"), slots.forSos(rest + hello(300).copy(greeting = false)))
    }

    @Test
    fun `a full phone lets the next SOS in once it has the ones that are connected`() {
        val full = List(6) { asked(it, 6_000L + it) }
        assertEquals(listOf("s5"), slots.toDrop(full, sosNearby = true, othersWaiting = false, sosWaiting = true))
        assertEquals(emptyList<String>(), slots.toDrop(full, sosNearby = true, othersWaiting = true, sosWaiting = false))
        assertEquals("there is room", emptyList<String>(), slots.toDrop(full.take(5), sosNearby = true, othersWaiting = false, sosWaiting = true))
        assertEquals("not before it got there", emptyList<String>(), slots.toDrop(List(6) { asked(it, 2_000) }, sosNearby = true, othersWaiting = false, sosWaiting = true))
        assertEquals(emptyList<String>(), slots.toDrop(List(6) { accepted(it) }, sosNearby = true, othersWaiting = false, sosWaiting = true))
    }

    @Test
    fun `a phone that connected by itself gives the free place back after a moment`() {
        assertEquals(emptyList<String>(), slots.toDrop(List(6) { ordinary(it, 1_000) }, sosNearby = false, othersWaiting = false))
        assertEquals(1, slots.toDrop(List(6) { ordinary(it, 12_000) }, sosNearby = false, othersWaiting = false).size)
    }

    @Test
    fun `in a crowd the longest visit makes way, without a crowd nobody is disturbed`() {
        val full = List(5) { ordinary(it, 61_000L + it) }
        assertEquals(listOf("m4"), slots.toDrop(full, sosNearby = false, othersWaiting = true))
        assertEquals(emptyList<String>(), slots.toDrop(full, sosNearby = false, othersWaiting = false))
        assertEquals(emptyList<String>(), slots.toDrop(full.take(3), sosNearby = false, othersWaiting = true))
    }

    @Test
    fun `in a crowd SOS phones and first responders signal four times as often as the rest`() {
        fun signal(sos: Boolean, responder: Boolean, heard: Int) = RadioPace.of(sos, false, responder, heard, false, config).signal
        assertEquals(Pace.SLOW, signal(sos = false, responder = false, heard = 51))
        assertEquals(Pace.MEDIUM, signal(sos = true, responder = false, heard = 51))
        assertEquals(Pace.MEDIUM, signal(sos = false, responder = true, heard = 51))
        assertEquals(Pace.FAST, signal(sos = true, responder = false, heard = 50))
        assertEquals(Pace.MEDIUM, signal(sos = false, responder = false, heard = 50))
        assertEquals(Pace.SLOW, RadioPace.of(false, false, false, 3, false, config).listen)
    }

    @Test
    fun `phones that connect and never say who they are do not hold up an SOS`() {
        fun silent(i: Int, openMs: Long, sos: Boolean = false) = LinkSlot("q$i", sos, keep = false, openForMs = openMs, greeting = true)
        val honest = List(5) { ordinary(it) }
        assertEquals("an honest handshake took at most half a second on two phones", Decision.OpenAfterDropping("m0"), slots.forSos(honest + silent(1, 1_900)))
        assertEquals("a silent one goes before anyone who can really be asked", Decision.OpenAfterDropping("q1"), slots.forSos(honest + silent(1, 2_000)))
        assertEquals("also when this phone had chosen it for its SOS", Decision.OpenAfterDropping("q1"), slots.forSos(List(5) { asked(it) } + silent(1, 2_000, sos = true)))
        assertEquals("nobody who is coming is touched", Decision.Wait, slots.forSos(List(5) { accepted(it) } + silent(1, 1_000)))
    }

    @Test
    fun `for an SOS the phones that never answered are tried last, and the others in the order of the last visit`() {
        val visits = mapOf("a" to 500L, "b" to 100L, "silent" to 1L)
        assertEquals(listOf("new", "b", "a", "silent"), LinkSlots.sosOrder(listOf("silent", "a", "new", "b"), neverAnswered = setOf("silent"), lastVisitMs = visits))
    }
}
