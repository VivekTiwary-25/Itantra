package com.chmod777.itantra.live

import com.chmod777.itantra.live.LiveSignal.HERE
import com.chmod777.itantra.live.LiveSignal.INVITE
import com.chmod777.itantra.live.LiveSignal.JOIN
import com.chmod777.itantra.live.LiveSignal.LEAVE
import com.chmod777.itantra.live.LiveSignal.SAY
import com.chmod777.itantra.rules.PlanConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCallTest {
    private val config = PlanConfig.DEFAULT
    private var nowMs = 0L

    /** Two or three phones. Signals wait in [air] until they are carried. */
    private inner class Phone(val name: String, firstId: String) {
        private var next = 0
        val call = LiveCall(config) { "$firstId${next++}" }
        fun send(all: List<LiveCall.Send>) { all.forEach { air += name to it } }
        val open get() = call.state as? LiveState.Open
    }

    private val air = ArrayDeque<Pair<String, LiveCall.Send>>()
    private val asha = Phone("asha", "a")
    private val ravi = Phone("ravi", "r")
    private val third = Phone("third", "t")
    private val phones = listOf(asha, ravi, third).associateBy { it.name }

    private fun carry() {
        var hops = 0
        while (air.isNotEmpty()) {
            check(++hops < 100) { "the phones answer each other for ever" }
            val (from, s) = air.removeFirst()
            phones.getValue(s.person).run { send(call.onSignal(from, s.id, s.signal, nowMs)) }
        }
    }

    private fun pass(ms: Long, vararg active: Phone, connected: Boolean = true) {
        repeat((ms / 1_000).toInt()) {
            nowMs += 1_000
            active.forEach { it.send(it.call.tick(nowMs)) }
            if (connected) carry() else air.clear()
        }
    }

    private fun openSession() {
        asha.send(asha.call.call("ravi", nowMs)); carry()
        ravi.send(ravi.call.join(nowMs)); carry()
    }

    @Test
    fun `it opens only after both said yes`() {
        asha.send(asha.call.call("ravi", nowMs)); carry()
        assertTrue(asha.call.state is LiveState.Calling)
        assertTrue(ravi.call.state is LiveState.Invited)
        assertFalse("words before the yes are ordinary messages", ravi.call.heard("asha", "a0", nowMs))
        ravi.send(ravi.call.join(nowMs)); carry()
        assertEquals("ravi", asha.open!!.person)
        assertEquals(asha.open!!.id, ravi.open!!.id)
        assertTrue(asha.call.heard("ravi", "a0", nowMs))
    }

    @Test
    fun `either can leave at any time, and the other is told`() {
        openSession()
        ravi.send(ravi.call.leave()); carry()
        assertEquals(LiveState.Idle, asha.call.state)
        assertEquals(listOf(LiveCall.Ended("ravi", LiveEnd.THEY_LEFT)), asha.call.takeEnded())
        openSession()
        asha.send(asha.call.leave()); carry()
        assertEquals(LiveState.Idle, ravi.call.state)
    }

    @Test
    fun `not now, no answer, and giving up`() {
        asha.send(asha.call.call("ravi", nowMs)); carry()
        ravi.send(ravi.call.leave()); carry()
        assertEquals(LiveEnd.NOT_NOW, asha.call.takeEnded().single().why)

        asha.send(asha.call.call("ravi", nowMs)); carry()
        pass(config.liveInviteMs, asha, ravi)
        assertEquals(LiveEnd.NO_ANSWER, asha.call.takeEnded().single().why)
        assertEquals(LiveState.Idle, ravi.call.state)
        assertEquals(LiveEnd.MISSED, ravi.call.takeEnded().last().why)
    }

    @Test
    fun `a yes that arrives after the caller gave up does not leave anyone alone in it`() {
        asha.send(asha.call.call("ravi", nowMs)); carry()
        asha.call.leave() // Its LEAVE is lost.
        ravi.send(ravi.call.join(nowMs)); carry()
        assertEquals(LiveState.Idle, asha.call.state)
        assertEquals(LiveState.Idle, ravi.call.state)
    }

    @Test
    fun `both calling each other at once ends in one session`() {
        asha.send(asha.call.call("ravi", nowMs))
        ravi.send(ravi.call.call("asha", nowMs))
        carry()
        assertEquals(asha.open!!.id, ravi.open!!.id)
        pass(120_000, asha, ravi)
        assertTrue(asha.open!!.reachable && ravi.open!!.reachable)
    }

    @Test
    fun `calling someone who is calling you is a yes`() {
        asha.send(asha.call.call("ravi", nowMs)); carry()
        ravi.send(ravi.call.call("asha", nowMs)); carry()
        assertEquals(asha.open!!.id, ravi.open!!.id)
    }

    @Test
    fun `a third person cannot get in, listen, or end it`() {
        openSession()
        val id = asha.open!!.id
        assertFalse(asha.call.heard("third", id, nowMs))
        asha.call.onSignal("third", id, LEAVE, nowMs)
        assertEquals(listOf(LEAVE), asha.call.onSignal("third", id, JOIN, nowMs).map { it.signal })
        assertEquals("ravi", asha.open!!.person)
        third.send(third.call.call("asha", nowMs)); carry()
        assertEquals("ravi", asha.open!!.person)
        assertEquals(LiveState.Idle, third.call.state)
        assertEquals(LiveCall.Ended("third", LiveEnd.MISSED), asha.call.takeEnded().single())
    }

    @Test
    fun `nobody can open it from outside without an invitation being answered here`() {
        listOf(JOIN, HERE, SAY).forEach { assertEquals(listOf(LEAVE), asha.call.onSignal("ravi", "x", it, nowMs).map { s -> s.signal }) }
        asha.call.onSignal("ravi", "x9", INVITE, nowMs)
        listOf(JOIN, HERE, SAY).forEach { asha.call.onSignal("ravi", "x9", it, nowMs) }
        assertTrue(asha.call.state is LiveState.Invited)
    }

    @Test
    fun `it goes on while they are heard, says out of reach, comes back, and ends by itself`() {
        openSession()
        pass(30 * 60_000, asha, ravi)
        assertTrue(asha.open!!.reachable)
        pass(config.liveSilentMs, asha, ravi, connected = false)
        assertFalse(asha.open!!.reachable)
        pass(config.liveBeatMs, asha, ravi)
        assertTrue(asha.open!!.reachable)
        pass(config.liveEndMs, asha, ravi, connected = false)
        assertEquals(LiveEnd.LOST, asha.call.takeEnded().last().why)
        assertEquals(LiveState.Idle, ravi.call.state)
    }

    @Test
    fun `old signals do not bring an ended session back`() {
        openSession()
        val id = asha.open!!.id
        asha.send(asha.call.leave()); carry()
        assertEquals(emptyList<Any>(), ravi.call.onSignal("asha", id, INVITE, nowMs))
        assertEquals(LiveState.Idle, ravi.call.state)
        // The end overtakes the invitation.
        ravi.call.onSignal("asha", "z", LEAVE, nowMs)
        ravi.call.onSignal("asha", "z", INVITE, nowMs)
        assertEquals(LiveState.Idle, ravi.call.state)
    }

    @Test
    fun `a phone whose app restarted must ask again`() {
        openSession()
        val again = Phone("ravi", "s")
        val calls = again.call.call("asha", nowMs).single()
        asha.call.onSignal("ravi", calls.id, INVITE, nowMs)
        assertTrue("the microphone does not open again by itself", asha.call.state is LiveState.Invited)
    }

    @Test
    fun `speaking replaces the still here signal`() {
        openSession()
        nowMs += config.liveBeatMs
        asha.call.onSaid(nowMs)
        assertEquals(emptyList<Any>(), asha.call.tick(nowMs + 1_000))
        assertEquals(listOf(HERE), asha.call.tick(nowMs + config.liveBeatMs).map { it.signal })
    }

    @Test
    fun `blocking them ends it and sends them nothing`() {
        openSession()
        asha.call.onPersonGone("ravi")
        assertEquals(LiveState.Idle, asha.call.state)
        assertTrue(air.isEmpty())
    }

    @Test
    fun `a sentence is spoken for twenty seconds, and after that only shown`() {
        val call = LiveCall { "id" }
        assertTrue(call.speaksAloud(0))
        assertTrue(call.speaksAloud(20_000))
        assertFalse(call.speaksAloud(20_001))
        assertFalse(call.speaksAloud(5 * 60_000))
    }
}
