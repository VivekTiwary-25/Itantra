package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LinkRoomTest {
    private val config = PlanConfig.DEFAULT
    private val room = LinkRoom(config)
    private fun ordinary(i: Int) = LinkSlot("m$i", sos = false, keep = false, openForMs = 100_000)

    @Test
    fun `a refusal beside two connections means room for two`() {
        assertEquals(6, room.places(0))
        assertTrue(room.onRefused("a", others = 2, atOnce = true, nowMs = 0))
        assertEquals(2, room.places(1_000))
    }

    @Test
    fun `with little room an SOS still takes the place of a message`() {
        val slots = LinkSlots(config)
        val open = List(2) { ordinary(it) }
        assertEquals("this is what it did before", LinkSlots.Decision.Open, slots.forSos(open))
        slots.places = 2
        assertEquals(LinkSlots.Decision.OpenAfterDropping("m0"), slots.forSos(open))
        assertEquals("messages still get one", LinkSlots.Decision.Open, slots.forMessages(emptyList(), sosNearby = false))
        assertEquals("also beside somebody's SOS", LinkSlots.Decision.Open, slots.forMessages(emptyList(), sosNearby = true))
        slots.ownSos = true
        assertEquals("but not with an own one", LinkSlots.Decision.Wait, slots.forMessages(emptyList(), sosNearby = true))
        assertEquals("the helper's answer needs the place soon", listOf("m1"), slots.toDrop(listOf(ordinary(1).copy(openForMs = 2_500)), sosNearby = true, othersWaiting = false))
        slots.ownSos = false
        assertEquals("one stays free for the helper's answer", LinkSlots.Decision.OpenAfterDropping("m1"), slots.forSos(listOf(ordinary(1))))
        assertEquals("unless what is open has to stay", LinkSlots.Decision.Open, slots.forSos(listOf(ordinary(1).copy(sos = true, keep = true))))
        assertEquals("a full phone lets an SOS in", listOf("m0"), slots.toDrop(open, sosNearby = true, othersWaiting = false, sosWaiting = true))
    }

    @Test
    fun `one phone that cannot be reached says nothing about room`() {
        repeat(5) { assertFalse(room.onRefused("far", others = 3, atOnce = false, nowMs = 0)) }
        assertEquals(6, room.places(0))
        assertTrue(room.onRefused("far too", others = 3, atOnce = false, nowMs = 0))
        assertEquals(3, room.places(0))
    }

    @Test
    fun `unless something else worked in between`() {
        room.onRefused("a", 3, false, 0)
        room.onConnected(others = 3)
        room.onRefused("b", 3, false, 0)
        assertEquals(6, room.places(0))
    }

    @Test
    fun `after a while one more is tried, later each time it is refused`() {
        room.onRefused("a", 2, true, 0)
        assertEquals(2, room.places(119_000))
        assertEquals(3, room.places(120_000))
        room.onRefused("a", 2, true, 121_000)
        room.onRefused("b", 2, true, 122_000)
        assertEquals("twice as long now", 2, room.places(121_000 + 239_000))
        assertEquals(3, room.places(121_000 + 240_000))
    }

    @Test
    fun `when the headphones are gone all places come back`() {
        room.onRefused("a", 1, true, 0)
        for (others in 1..5) room.onConnected(others)
        assertEquals(6, room.places(0))
    }

    @Test
    fun `there is always one place`() {
        room.onRefused("a", 0, true, 0)
        assertEquals(1, room.places(0))
    }

    @Test
    fun `pauses grow, and an SOS never waits long`() {
        val pauses = ConnectPauses(config, Random(1))
        fun wait(forSos: Boolean, from: Long) = generateSequence(from) { it + 100 }.first { pauses.mayTry("a", it, forSos) } - from
        assertEquals(0, wait(false, 0))
        val waits = List(8) { pauses.onTrouble("a", it * 1_000_000L); wait(false, it * 1_000_000L) to wait(true, it * 1_000_000L) }
        assertTrue("$waits", waits.first().first in 1_000..2_000 && waits.last().first in 60_000..120_000)
        assertTrue("$waits", waits.all { it.second <= config.connectPauseSosMs })
        assertTrue("somebody else is not made to wait", pauses.mayTry("b", 7_000_001, false))
        pauses.onGood("a")
        assertEquals(0, wait(false, 7_000_001))
    }
}
