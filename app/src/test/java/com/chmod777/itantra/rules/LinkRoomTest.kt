package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LinkRoomTest {
    private val config = PlanConfig.DEFAULT
    private val room = LinkRoom(config)
    private fun refused(others: Int, at: Long) { room.onRefused("a", others, at); room.onRefused("b", others, at) }
    private fun ordinary(i: Int) = LinkSlot("m$i", sos = false, keep = false, openForMs = 100_000)

    @Test
    fun `two phones that refuse beside two connections mean room for two`() {
        assertEquals(6, room.places(0))
        repeat(5) { assertFalse(room.onRefused("a", others = 2, nowMs = 0)) }
        assertEquals("one that refuses may be full itself, or far away", 6, room.places(0))
        assertTrue(room.onRefused("b", others = 2, nowMs = 0))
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
    fun `in a crowd of full phones what is really open counts`() {
        for ((i, others) in listOf(4, 3, 1).withIndex()) refused(others, 1_000L * i)
        assertEquals(1, room.places(5_000))
        room.onOpen(4)
        assertEquals(4, room.places(6_000))
        room.onOpen(2)
        assertEquals("fewer open says nothing", 4, room.places(7_000))
    }

    @Test
    fun `with an own SOS a single place is not believed for long`() {
        refused(1, 0)
        assertEquals(1, room.places(119_000))
        assertEquals(2, room.places(119_000, ownSos = true))
        assertEquals("then the usual time again", 2, room.places(130_000, ownSos = true))
        refused(1, 130_000)
        assertEquals("twice as long", 1, room.places(139_000, ownSos = true))
        assertEquals(2, room.places(140_000, ownSos = true))
    }

    @Test
    fun `among many phones a refusal says nothing about room`() {
        room.around = 40
        refused(2, 0)
        assertEquals(6, room.places(1_000))
        room.around = 12
        assertEquals("nothing was learnt there", 6, room.places(2_000))
        refused(2, 3_000)
        assertEquals(2, room.places(4_000))
        room.around = 40
        assertEquals(6, room.places(5_000))
    }

    @Test
    fun `an SOS gets its place at the first refusal`() {
        assertEquals(LinkSlots.Decision.OpenAfterDropping("m0"), LinkSlots(config).forSos(List(2) { ordinary(it) }, places = 2))
    }

    @Test
    fun `unless something else worked in between`() {
        room.onRefused("a", 3, 0)
        room.onConnected(others = 3)
        room.onRefused("b", 3, 0)
        assertEquals(6, room.places(0))
    }

    @Test
    fun `after a while one more is tried, later each time it is refused`() {
        refused(2, 0)
        assertEquals(2, room.places(119_000))
        assertEquals(3, room.places(120_000))
        refused(2, 121_000)
        refused(2, 121_000)
        assertEquals("twice as long now", 2, room.places(121_000 + 239_000))
        assertEquals(3, room.places(121_000 + 240_000))
    }

    @Test
    fun `when the headphones are gone all places come back`() {
        refused(1, 0)
        for (others in 1..5) room.onConnected(others)
        assertEquals(6, room.places(0))
    }

    @Test
    fun `a refusal beside nothing says nothing about room`() {
        refused(0, 0)
        assertEquals(6, room.places(0))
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
