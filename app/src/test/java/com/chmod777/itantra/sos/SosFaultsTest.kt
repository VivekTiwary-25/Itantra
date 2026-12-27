package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.SosCancelFrame
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.protocol.SosChatFrame
import com.chmod777.itantra.protocol.SosResumeFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.sos.IncomingSos.Phase
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One SOS between real engines, from the first signal to the end, with everything that can go wrong between. */
class SosFaultsTest {
    private fun world(block: suspend TestScope.(SosWorld) -> Unit) = runTest { block(SosWorld(this)) }

    // ------------------------------------------------------------------- the list

    @Test
    fun `the longest waiting people never vanish from the list`() = world { w ->
        val me = w.phone("me")
        w.autoConnect = false
        val ids = List(250) { i ->
            val sender = w.phone("s$i")
            w.link(me, sender)
            val offer = signedOffer(me.live.last().handshakeHash)
            me.sos.onFrame(me.live.last(), offer)
            if (i % 100 == 99) w.run(61) // The phone-wide limit on new ones per minute.
            offer.idHex()
        }
        assertTrue(me.list.filter { it.isOpen }.map { it.sosIdHex }.toSet().containsAll(ids))
    }

    @Test
    fun `restarting the sending phone does not get round the limit on new SOS`() = world { w ->
        val me = w.phone("me")
        val flooder = w.phone("flooder")
        w.autoConnect = false
        repeat(300) {
            flooder.restart()
            w.link(me, flooder)
            me.sos.onFrame(me.live.single(), signedOffer(me.live.single().handshakeHash))
        }
        assertEquals(120, me.list.size)
    }

    // ------------------------------------------------------------------- helpers

    @Test
    fun `a helper lost after three minutes does not end the SOS`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(5)
        assertEquals(AcceptResult.ACCEPTED, w.accept(helper, asker))
        assertEquals(HelpState.COMING, asker.mine!!.help)
        w.run(170)
        helper.sos.stillGoing(asker.mine!!.sosIdHex)
        w.run(30)
        helper.walkAway(asker)
        w.run(59)
        assertEquals("a short gap changes nothing", HelpState.COMING, asker.mine!!.help)
        val newcomer = w.phone("newcomer")
        w.run(10)
        assertEquals(HelpState.OUT_OF_CONTACT, asker.mine!!.help)
        assertFalse(asker.mine!!.someoneIsComing)
        w.run(5)
        assertEquals(1, newcomer.offersFrom(asker))
    }

    @Test
    fun `a helper who comes back within a minute carries on and nobody new is asked`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(3)
        w.accept(helper, asker)
        helper.walkAway(asker)
        val other = w.phone("other")
        w.run(40)
        helper.comeBack(asker)
        w.run(5)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertEquals(0, other.offersFrom(asker))
        assertEquals(1, helper.offersFrom(asker))
    }

    @Test
    fun `whoever accepts while the first helper is away takes over, and the first one learns it`() = world { w ->
        val asker = w.phone("asker")
        val first = w.phone("first")
        val second = w.phone("second")
        asker.sos.startSos(null, "en")
        w.run(5)
        w.accept(first, asker)
        first.walkAway(asker)
        w.run(65)
        assertEquals(AcceptResult.ACCEPTED, w.accept(second, asker))
        w.run(2)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        first.comeBack(asker)
        w.run(5)
        assertEquals(Phase.OFFERED, first.list.single().phase)
        assertEquals(HelpState.COMING, first.list.single().help)
        assertEquals(Phase.ACTIVE, second.list.single().phase)
    }

    @Test
    fun `a helper who accepts and does nothing is released within four minutes`() = world { w ->
        val asker = w.phone("asker")
        val idle = w.phone("idle")
        val other = w.phone("other")
        asker.sos.startSos(null, "en")
        w.run(5)
        w.accept(idle, asker)
        w.run(1)
        assertEquals(HelpState.COMING, other.list.single().help)
        w.run(235)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        w.run(10)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        assertEquals(Phase.OFFERED, idle.list.single().phase)
        assertEquals("the others hear that the place is free", 1, other.count<SosEvent.NeedsHelpAgain>())
        assertEquals(AcceptResult.ACCEPTED, w.accept(other, asker))
    }

    @Test
    fun `the connection to a new helper is protected at once, on both phones`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(10) // The helper's phone has confirmed the SOS, so it is an ordinary connection again.
        assertFalse(helper.shortId in asker.kept)
        // No second may pass: in a crowd Bluetooth makes room all the time.
        w.accept(helper, asker)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertTrue("on the asker's phone", helper.shortId in asker.kept)
        assertTrue("on the helper's phone", asker.shortId in helper.kept)
    }

    @Test
    fun `one tap keeps a helper, and arriving stops the timer`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        w.run(200)
        assertTrue(helper.list.single().stillGoingDueAtMs!! <= w.clock.elapsedMs())
        helper.sos.stillGoing(asker.mine!!.sosIdHex)
        w.run(200)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        asker.sos.markHelperHere()
        w.run(3_000)
        assertEquals(HelpState.HERE, asker.mine!!.help)
        assertTrue(helper.list.single().arrived)
        assertNull(helper.list.single().stillGoingDueAtMs)
    }

    @Test
    fun `a helper who cannot go is released at once and cannot end the SOS`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        helper.sos.cannotGo(asker.mine!!.sosIdHex)
        w.run(1)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        assertEquals(Phase.DECLINED, helper.list.single().phase)
        assertTrue(helper.list.single().isOpen)
    }

    @Test
    fun `on the way to one person at a time, with several once they have arrived`() = world { w ->
        val a = w.phone("a", SosReceiving.OFF)
        val b = w.phone("b", SosReceiving.OFF)
        val helper = w.phone("helper")
        a.sos.startSos(null, "en")
        b.sos.startSos(null, "en")
        w.run(3)
        assertEquals(AcceptResult.ACCEPTED, w.accept(helper, a))
        assertEquals(AcceptResult.ALREADY_GOING_TO_SOMEONE, w.accept(helper, b))
        a.sos.markHelperHere()
        w.run(1)
        assertEquals(AcceptResult.ACCEPTED, w.accept(helper, b))
        w.run(1)
        assertEquals(2, helper.list.count { it.phase == Phase.ACTIVE })
    }

    @Test
    fun `someone whose phone went dark after the helper arrived does not count as being helped for ever`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        asker.sos.markHelperHere()
        w.run(1)
        assertTrue(helper.sos.helpingSomeone)
        helper.walkAway(asker)
        w.run(29 * 60)
        assertTrue(helper.sos.helpingSomeone)
        w.run(2 * 60)
        assertFalse(helper.sos.helpingSomeone)
    }

    @Test
    fun `a helper who can still hear the sender does not call every other SOS phone`() = world { w ->
        val asker = w.phone("asker")
        val others = List(5) { w.phone("o$it", SosReceiving.OFF) }
        val helper = w.phone("helper")
        others.forEach { it.outOfRange += asker }
        asker.sos.startSos(null, "en")
        w.run(2)
        others.forEach { it.sos.startSos(null, "en") }
        w.accept(helper, asker)
        w.run(1)
        w.autoConnect = false
        others.forEach { w.unlink(helper, it) }
        w.unlink(helper, asker)
        w.run(2)
        assertEquals(setOf(asker.shortId), helper.wanted - others.filter { o -> helper.list.any { it.sosIdHex == o.mine!!.sosIdHex } }.map { it.shortId })
        assertTrue(others.none { it.shortId in helper.wanted })
    }

    @Test
    fun `only one of two people who accept at the same moment is the helper`() = world { w ->
        val asker = w.phone("asker")
        val helpers = List(2) { w.phone("h$it") }
        asker.sos.startSos(null, "en")
        w.run(3)
        helpers.forEach { it.sos.accept(asker.mine!!.sosIdHex) }
        w.run(2)
        assertEquals(1, helpers.count { it.list.single().phase == Phase.ACTIVE })
        assertEquals(1, helpers.count { it.list.single().phase == Phase.OFFERED && it.list.single().help == HelpState.COMING })
    }

    @Test
    fun `an accept that never gets through is given up, and the helper is told`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        helper.walkAway(asker)
        w.accept(helper, asker)
        assertEquals(Phase.ACCEPTED_WAITING, helper.list.single().phase)
        w.run(62)
        assertEquals(Phase.OFFERED, helper.list.single().phase)
        assertTrue(helper.list.single().couldNotReach)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
    }

    @Test
    fun `an accept made while out of reach arrives when the phones meet again`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        helper.walkAway(asker)
        w.accept(helper, asker)
        w.run(20)
        helper.comeBack(asker)
        w.run(3)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertEquals(Phase.ACTIVE, helper.list.single().phase)
    }

    // ------------------------------------------------------------------- ending

    @Test
    fun `a second SOS works straight after the first one ends`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(SosCategory.MEDICAL, "en")
        w.run(2)
        val first = asker.mine!!.sosIdHex
        asker.sos.cancelSos()
        w.run(1)
        assertNull(asker.mine)
        assertEquals(Phase.ENDED, helper.list.single().phase)
        asker.sos.startSos(SosCategory.TRAPPED, "en")
        w.run(2)
        assertNotEquals(first, asker.mine!!.sosIdHex)
        assertEquals(1, helper.list.count { it.isOpen })
        assertEquals(2, helper.count<SosEvent.Asked>())
    }

    @Test
    fun `starting over ends the first SOS for everyone, helper included`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        val first = asker.mine!!.sosIdHex
        asker.sos.startSos(null, "en")
        w.run(2)
        assertEquals(Phase.ENDED, helper.list.single { it.sosIdHex == first }.phase)
        assertNull(helper.list.single { it.sosIdHex == first }.stillGoingDueAtMs)
    }

    @Test
    fun `a phone that was away when the SOS ended finds out when it is back`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        helper.walkAway(asker)
        asker.sos.cancelSos()
        asker.restart()
        w.run(30)
        assertTrue(helper.list.single().isOpen)
        helper.comeBack(asker)
        w.link(helper, asker)
        w.run(1)
        assertEquals(Phase.ENDED, helper.list.single().phase)
    }

    @Test
    fun `an SOS that stopped signalling is checked before it is believed to be over`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        helper.walkAway(asker)
        asker.sos.cancelSos()
        w.run(5)
        helper.comeBack(asker)
        w.run(3)
        assertEquals(Phase.ENDED, helper.list.single().phase)
    }

    // ------------------------------------------------------------------- asking

    @Test
    fun `off is never asked, a phone with its own SOS is never asked, and nobody is asked twice`() = world { w ->
        val asker = w.phone("asker")
        val off = w.phone("off", SosReceiving.OFF)
        val busy = w.phone("busy")
        val near = w.phone("near")
        busy.sos.startSos(null, "en")
        asker.sos.startSos(null, "en")
        w.run(400)
        assertEquals(0, off.offersFrom(asker))
        // Its signal could be faked, so the connected phone may be tried. It knows better and shows nothing.
        assertEquals(0, busy.list.size)
        assertEquals(0, busy.count<SosEvent.Asked>())
        assertEquals(1, near.offersFrom(asker))
        assertEquals(1, asker.mine!!.askedCount)
    }

    @Test
    fun `a choice made while already connected counts at once`() = world { w ->
        val asker = w.phone("asker")
        val other = w.phone("other", SosReceiving.OFF)
        w.link(asker, other)
        w.run(2)
        other.receiving = SosReceiving.FIRST_RESPONDER
        other.sos.receiving = SosReceiving.FIRST_RESPONDER
        asker.sos.startSos(null, "en")
        w.run(2)
        assertEquals(1, other.list.size)
        assertEquals(IncomingSos.Phase.OFFERED, other.list.single().phase)
    }

    @Test
    fun `an SOS that was lost with its connection is sent again when they meet again`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        w.link(asker, helper)
        asker.losesFrames = true
        asker.sos.startSos(null, "en")
        w.run(1)
        assertTrue("the connection that carries the SOS must not be dropped", helper.shortId in asker.kept)
        w.unlink(asker, helper)
        asker.losesFrames = false
        w.run(3)
        assertEquals(1, helper.list.size)
        assertEquals(1, asker.mine!!.askedCount)
        assertFalse("once it is there, the place is free for others", helper.shortId in asker.kept)
    }

    @Test
    fun `an SOS that vanished on a dead connection is sent again on the next one, however late that is`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        w.link(asker, helper)
        asker.losesFrames = true
        asker.sos.startSos(null, "en")
        // Longer than a phone has to confirm it.
        w.run(27)
        w.unlink(asker, helper)
        asker.losesFrames = false
        w.run(3)
        assertEquals("before, it was left out for a minute", 1, helper.list.size)
        assertEquals(1, asker.mine!!.askedCount)
    }

    @Test
    fun `also when the connection ends just before the time to confirm is over`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        w.link(asker, helper)
        asker.losesFrames = true
        asker.sos.startSos(null, "en")
        w.run(18)
        w.autoConnect = false
        w.unlink(asker, helper)
        asker.losesFrames = false
        w.run(4)
        w.link(asker, helper)
        w.run(2)
        assertEquals("before, it was left out for a minute", 1, helper.list.size)
    }

    @Test
    fun `three normal phones at first, every first responder at once, more as time passes`() = world { w ->
        val asker = w.phone("asker")
        val normal = List(20) { w.phone("n$it", signalDbm = -50 - it) }
        val responders = List(4) { w.phone("r$it", SosReceiving.FIRST_RESPONDER, -95) }
        asker.sos.startSos(null, "en")
        w.run(5)
        assertEquals(4, responders.sumOf { it.offersFrom(asker) })
        assertEquals(normal.take(3), normal.filter { it.offersFrom(asker) > 0 })
        w.run(10)
        assertEquals(8, normal.count { it.offersFrom(asker) > 0 })
        w.run(30)
        assertEquals(13, normal.count { it.offersFrom(asker) > 0 })
    }

    @Test
    fun `a phone it cannot reach makes way for another and is not counted as asked`() = world { w ->
        val asker = w.phone("asker")
        w.autoConnect = false
        val deaf = List(3) { w.phone("deaf$it", signalDbm = -40) }
        val good = w.phone("good", signalDbm = -80)
        w.link(asker, good)
        asker.sos.startSos(null, "en")
        w.run(5)
        assertEquals(0, asker.mine!!.askedCount)
        w.run(20)
        assertEquals(1, good.offersFrom(asker))
        assertEquals(1, asker.mine!!.askedCount)
        assertEquals(0, deaf.sumOf { it.offersFrom(asker) })
    }

    @Test
    fun `phones that connect and say nothing do not hold up the next ones`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper", signalDbm = -80)
        repeat(12) {
            val id = "%016x".format(it + 1)
            asker.silentPhones += id
            asker.fakeSignals += NearbyPhone(id, -40, SosReceiving.NORMAL)
        }
        asker.sos.startSos(null, "en")
        w.run(14)
        assertEquals("before, each of them kept its turn for 20 seconds", 1, helper.offersFrom(asker))
        assertEquals(1, asker.mine!!.askedCount)
    }

    @Test
    fun `a phone that seemed silent is asked as soon as it says who it is`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        w.autoConnect = false
        asker.sos.startSos(null, "en")
        w.run(1)
        // Both phones connected at once, and the connection that was one too many ended before its handshake.
        asker.fakeSignals += NearbyPhone(helper.shortId, -60, SosReceiving.NORMAL, silentAtMs = w.clock.elapsedMs())
        w.run(2)
        w.link(asker, helper)
        w.run(1)
        assertEquals("before, it was left out for a minute", 1, helper.offersFrom(asker))
        assertEquals(1, asker.mine!!.askedCount)
    }

    @Test
    fun `a connected phone that never confirms the SOS does not get its turn back at once`() = world { w ->
        val asker = w.phone("asker")
        val deaf = w.phone("deaf")
        deaf.losesFrames = true
        asker.sos.startSos(null, "en")
        w.run(70)
        assertEquals(1, deaf.offersFrom(asker))
        w.run(20)
        assertEquals(2, deaf.offersFrom(asker))
    }

    @Test
    fun `after fifteen minutes it goes quiet but stays open, and the sender can ask loudly again`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(905)
        assertTrue(asker.mine!!.quiet)
        assertTrue(asker.sos.signal.value.open)
        val late = w.phone("late")
        w.run(60)
        assertEquals(0, late.offersFrom(asker))
        assertEquals("a quiet SOS can still be accepted", AcceptResult.ACCEPTED, w.accept(helper, asker))
        helper.sos.cannotGo(asker.mine!!.sosIdHex)
        w.run(3)
        assertFalse(asker.mine!!.quiet)
        assertEquals(1, late.offersFrom(asker))
        w.run(905)
        assertTrue(asker.mine!!.quiet)
        asker.sos.askLoudlyAgain()
        w.run(3)
        assertEquals(2, late.offersFrom(asker))
        assertEquals(2, late.count<SosEvent.Asked>())
    }

    @Test
    fun `it goes out without a reason and the words follow when there are some`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "hi")
        w.run(2)
        assertTrue(helper.list.single().words.isEmpty)
        asker.sos.say("मेरा पैर", "hi")
        w.run(1)
        assertEquals("मेरा पैर", helper.list.single().words.text)
        asker.sos.say("मेरा पैर फँस गया है", "hi", SosCategory.TRAPPED)
        w.run(1)
        assertEquals("मेरा पैर फँस गया है", helper.list.single().words.text)
        assertEquals(SosCategory.TRAPPED, helper.list.single().words.category)
    }

    @Test
    fun `an SOS never travels further than one phone`() = world { w ->
        val asker = w.phone("asker")
        val middle = w.phone("middle")
        val far = w.phone("far")
        far.outOfRange += asker
        asker.sos.startSos(null, "en")
        w.link(middle, far)
        w.run(120)
        assertEquals(1, middle.list.size)
        assertEquals(0, far.list.size)
    }

    // ------------------------------------------------------------------- chat and restarts

    @Test
    fun `the chat is on both phones after both restart, and goes on`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = asker.mine!!.sosIdHex
        w.accept(helper, asker)
        asker.sos.sendChat(id, "I am on the second floor", "en")
        helper.sos.sendChat(id, "Coming", "en")
        w.run(2)
        helper.restart()
        w.run(5)
        assertEquals("the same helper, not a new one", Phase.ACTIVE, helper.list.single().phase)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        asker.restart()
        w.run(5)
        assertEquals(id, asker.mine!!.sosIdHex)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        asker.sos.sendChat(id, "Hurry", "en")
        helper.sos.sendChat(id, "Two minutes", "en")
        w.run(2)
        assertEquals(listOf("I am on the second floor", "Coming", "Hurry", "Two minutes"), asker.mine!!.chat.map { it.text })
        assertEquals(asker.mine!!.chat.map { it.text }.toSet(), helper.list.single().chat.map { it.text }.toSet())
        assertEquals(4, helper.list.single().chat.size)
        assertEquals(1, helper.count<SosEvent.Asked>())
    }

    @Test
    fun `a helper who has arrived can restart their phone and stays the helper`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        w.run(1)
        asker.sos.markNearbyVerified(asker.mine!!.sosIdHex, asker.mine!!.shortAuthString!!)
        w.run(1)
        helper.restart()
        w.run(100)
        assertEquals(HelpState.HERE, asker.mine!!.help)
        assertTrue(helper.list.single().arrived)
        helper.sos.sendChat(asker.mine!!.sosIdHex, "Back", "en")
        w.run(1)
        assertEquals("Back", asker.mine!!.chat.last().text)
        assertEquals(SosTrustState.NEARBY_DEVICE_VERIFIED, asker.mine!!.trust)
    }

    @Test
    fun `lines written while apart arrive once when the phones meet again`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        val id = asker.mine!!.sosIdHex
        helper.sos.sendChat(id, "one", "en")
        w.run(1)
        helper.walkAway(asker)
        helper.sos.sendChat(id, "two", "en")
        asker.sos.sendChat(id, "three", "en")
        w.run(10)
        helper.comeBack(asker)
        w.run(3)
        assertEquals(listOf("one", "three", "two"), asker.mine!!.chat.map { it.text })
        assertEquals(listOf("one", "two", "three"), helper.list.single().chat.map { it.text })
    }

    @Test
    fun `a new helper does not see what was said to the one before`() = world { w ->
        val asker = w.phone("asker")
        val first = w.phone("first")
        val second = w.phone("second")
        asker.sos.startSos(null, "en")
        w.run(5)
        val id = asker.mine!!.sosIdHex
        w.accept(first, asker)
        asker.sos.sendChat(id, "for the first helper", "en")
        first.sos.cannotGo(id)
        w.run(1)
        w.accept(second, asker)
        asker.sos.sendChat(id, "for the second helper", "en")
        w.run(1)
        assertEquals(listOf("for the second helper"), second.list.single().chat.map { it.text })
    }

    @Test
    fun `finished chats are kept and finished SOS without one make room`() = world { w ->
        val me = w.phone("me")
        val asker = w.phone("asker")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(me, asker)
        val id = asker.mine!!.sosIdHex
        me.sos.sendChat(id, "hello", "en")
        asker.sos.cancelSos()
        w.run(1)
        repeat(230) {
            asker.sos.startSos(null, "en")
            w.run(11)
            asker.sos.cancelSos()
            w.run(1)
        }
        assertEquals(200, me.list.size)
        assertEquals(listOf("hello"), me.list.single { it.sosIdHex == id }.chat.map { it.text })
        me.restart()
        assertEquals(listOf("hello"), me.list.single { it.sosIdHex == id }.chat.map { it.text })
    }

    // ------------------------------------------------------------------- the code and attackers

    @Test
    fun `both phones show the same six digits, and matching stops the timer on both`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        w.run(1)
        assertNotNull(asker.mine!!.shortAuthString)
        assertEquals(asker.mine!!.shortAuthString, helper.list.single().shortAuthString)
        helper.sos.markNearbyVerified(asker.mine!!.sosIdHex, asker.mine!!.shortAuthString!!)
        assertNotNull("matching on the helper's phone alone stops nothing", helper.list.single().stillGoingDueAtMs)
        asker.sos.markNearbyVerified(asker.mine!!.sosIdHex, asker.mine!!.shortAuthString!!)
        w.run(600)
        assertEquals(HelpState.HERE, asker.mine!!.help)
        assertNull(helper.list.single().stillGoingDueAtMs)
    }

    @Test
    fun `an offer copied to another connection is refused`() = world { w ->
        val me = w.phone("me")
        val thief = w.phone("thief")
        w.autoConnect = false
        w.link(me, thief)
        me.sos.onFrame(me.live.single(), signedOffer(ByteArray(32) { 5 }))
        assertEquals(0, me.list.size)
    }

    @Test
    fun `nobody else can end, answer or speak in someone's SOS`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        val stranger = w.phone("stranger", SosReceiving.OFF)
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        val id = SosShared.bytes(asker.mine!!.sosIdHex)
        w.link(stranger, helper)
        w.link(stranger, asker)
        val toHelper = stranger.live.first { it.peer === helper }
        val toAsker = stranger.live.first { it.peer === asker }
        val forged = Primitives.ed25519Sign(Primitives.randomBytes(32), Domains.SOS_CANCEL, SosCancelFrame.signedBytes(id))
        listOf(
            SosCancelFrame(id, forged), SosSimpleFrame(FrameType.SOS_CONFIRM, id), SosSimpleFrame(FrameType.SOS_ARRIVED, id),
            SosChatFrame(id, 99, "en", "go away"), SosResumeFrame(id, ByteArray(32)),
        ).forEach { toHelper.sendFrame(it) }
        listOf(SosSimpleFrame(FrameType.SOS_END, id), SosChatFrame(id, 99, "en", "go away"), SosResumeFrame(id, ByteArray(32)))
            .forEach { toAsker.sendFrame(it) }
        w.run(2)
        assertEquals(Phase.ACTIVE, helper.list.single().phase)
        assertFalse(helper.list.single().arrived)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertEquals(0, helper.list.single().chat.size + asker.mine!!.chat.size)
        asker.sos.sendChat(asker.mine!!.sosIdHex, "private", "en")
        w.run(1)
        assertTrue(stranger.list.isEmpty())
        assertEquals("private", helper.list.single().chat.single().text)
    }

    @Test
    fun `an uninvited confirm does not open a conversation`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        asker.live.single().sendFrame(SosSimpleFrame(FrameType.SOS_CONFIRM, SosShared.bytes(asker.mine!!.sosIdHex)))
        w.run(1)
        assertEquals(Phase.OFFERED, helper.list.single().phase)
    }
}
