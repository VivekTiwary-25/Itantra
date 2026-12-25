package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.SosCancelFrame
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.protocol.SosEndReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Faults that would lose a person in a crowd. Each of these failed before it was fixed. */
class SosFaultsTest {
    @Test
    fun `the longest waiting people never vanish from the list`() = runTest {
        val phone = SosHarness(this)
        phone.sos.availableToHelp = true
        val offers = List(200) { strangerOffer() }
        offers.forEachIndexed { i, offer -> phone.sos.onFrame(phone.join("p$i"), offer) }
        val shown = phone.sos.incomingOffers.value.map { it.sosIdHex }.toSet()
        assertEquals(offers.map { it.idHex() }.toSet(), shown)
    }

    @Test
    fun `ended entries make room, open ones are never dropped`() = runTest {
        val phone = SosHarness(this)
        phone.sos.availableToHelp = true
        val gone = List(150) { i -> phone.join("gone$i").also { phone.sos.onFrame(it, strangerOffer()) } }
        gone.forEach { phone.leave(it) }
        val open = List(250) { strangerOffer() }
        open.forEachIndexed { i, offer -> phone.sos.onFrame(phone.join("p$i"), offer) }
        val shown = phone.sos.incomingOffers.value.map { it.sosIdHex }.toSet()
        assertTrue(shown.containsAll(open.map { it.idHex() }))
    }

    @Test
    fun `a helper lost after three minutes does not end the SOS`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(60)
        phone.reply(helper, FrameType.SOS_ACCEPT, helper.offers().first().sosId)
        assertEquals(OutgoingSosState.Phase.CONNECTED, phone.sos.outgoing.value!!.phase)
        phone.run(140)
        phone.leave(helper)
        phone.run(70)
        assertEquals(OutgoingSosState.Phase.SEARCHING, phone.sos.outgoing.value!!.phase)
        val newcomer = phone.join("newcomer")
        phone.run(40)
        assertEquals(1, newcomer.offers().size)
    }

    @Test
    fun `a helper who accepts and does nothing is released within four minutes`() = runTest {
        val phone = SosHarness(this)
        val silent = phone.join("silent")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(1)
        phone.reply(silent, FrameType.SOS_ACCEPT, silent.offers().first().sosId)
        phone.run(250)
        assertEquals(OutgoingSosState.Phase.SEARCHING, phone.sos.outgoing.value!!.phase)
    }

    @Test
    fun `a second SOS works straight after the first one ends`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(2)
        val first = helper.offers().single().idHex()
        phone.sos.cancelSos()
        phone.run(2)
        assertNull("the finished SOS must not linger as the current one", phone.sos.outgoing.value)
        phone.sos.startSos(SosCategory.TRAPPED, "en")
        phone.run(2)
        assertEquals(OutgoingSosState.Phase.SEARCHING, phone.sos.outgoing.value!!.phase)
        assertNotEquals(first, helper.offers().last().idHex())
    }

    @Test
    fun `a helper who comes back within a minute carries on and nobody new is asked`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(1)
        phone.reply(helper, FrameType.SOS_ACCEPT, helper.offers().first().sosId)
        phone.leave(helper)
        val other = phone.join("other")
        phone.run(40)
        phone.reopen(helper)
        phone.run(5)
        assertEquals(OutgoingSosState.Phase.CONNECTED, phone.sos.outgoing.value!!.phase)
        assertEquals(1, helper.offers().size)
        assertEquals(0, other.offers().size)
    }

    @Test
    fun `one tap keeps a helper, and arriving stops the timer`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(1)
        val id = helper.offers().first().sosId
        phone.reply(helper, FrameType.SOS_ACCEPT, id)
        phone.run(200)
        phone.reply(helper, FrameType.SOS_GOING, id)
        phone.run(200)
        assertEquals(OutgoingSosState.Phase.CONNECTED, phone.sos.outgoing.value!!.phase)
        phone.sos.markHelperHere()
        phone.run(3_000)
        assertEquals(OutgoingSosState.Phase.CONNECTED, phone.sos.outgoing.value!!.phase)
    }

    @Test
    fun `a helper who leaves cannot end the SOS`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(1)
        val id = helper.offers().first().sosId
        phone.reply(helper, FrameType.SOS_ACCEPT, id)
        phone.reply(helper, FrameType.SOS_END, id)
        phone.run(2)
        assertEquals(OutgoingSosState.Phase.SEARCHING, phone.sos.outgoing.value!!.phase)
    }

    @Test
    fun `an uninvited confirm does not open a conversation`() = runTest {
        val phone = SosHarness(this)
        phone.sos.availableToHelp = true
        val sender = phone.join("sender")
        val offer = strangerOffer()
        phone.sos.onFrame(sender, offer)
        phone.reply(sender, FrameType.SOS_CONFIRM, offer.sosId)
        assertEquals(IncomingSos.Phase.OFFERED, phone.sos.incomingOffers.value.single().phase)
    }

    @Test
    fun `a helper on the way learns that the sender cancelled`() = runTest {
        val phone = SosHarness(this)
        phone.sos.availableToHelp = true
        val sender = phone.join("sender")
        val seed = Primitives.randomBytes(32)
        val offer = strangerOffer(seed)
        phone.sos.onFrame(sender, offer)
        phone.sos.accept(offer.idHex())
        phone.reply(sender, FrameType.SOS_CONFIRM, offer.sosId)
        assertEquals(IncomingSos.Phase.ACTIVE, phone.sos.incomingOffers.value.single().phase)
        val reason = SosEndReason.USER_CANCELLED
        val signature = Primitives.ed25519Sign(seed, Domains.SOS_CANCEL, SosCancelFrame.signedBytes(offer.sosId, reason))
        phone.sos.onFrame(sender, SosCancelFrame(offer.sosId, reason, signature))
        assertEquals(IncomingSos.Phase.ENDED, phone.sos.incomingOffers.value.single().phase)
        assertNull(phone.sos.incomingOffers.value.single().stillGoingDueAtMs)
    }

    @Test
    fun `starting over tells everyone that the first SOS is finished`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(2)
        val first = helper.offers().single().idHex()
        phone.sos.startSos(SosCategory.TRAPPED, "en")
        phone.run(2)
        assertEquals(listOf(first), helper.sent.filterIsInstance<SosCancelFrame>().map { it.sosId.toHex() })
    }

    @Test
    fun `matching codes on the sender's phone stops the timer on both`() = runTest {
        val phone = SosHarness(this)
        val helper = phone.join("helper")
        phone.sos.startSos(SosCategory.MEDICAL, "en")
        phone.run(1)
        phone.reply(helper, FrameType.SOS_ACCEPT, helper.offers().first().sosId)
        phone.sos.markNearbyVerified(phone.sos.outgoing.value!!.sosIdHex)
        phone.run(1)
        assertEquals(1, helper.simple(FrameType.SOS_ARRIVED).size)
        phone.run(600)
        assertEquals(OutgoingSosState.Phase.CONNECTED, phone.sos.outgoing.value!!.phase)
    }

    @Test
    fun `a helper matching the codes alone is still asked whether they are going`() = runTest {
        val phone = SosHarness(this)
        phone.sos.availableToHelp = true
        val sender = phone.join("sender")
        val offer = strangerOffer()
        phone.sos.onFrame(sender, offer)
        phone.sos.accept(offer.idHex())
        phone.reply(sender, FrameType.SOS_CONFIRM, offer.sosId)
        phone.sos.markNearbyVerified(offer.idHex())
        assertNotNull(phone.sos.incomingOffers.value.single().stillGoingDueAtMs)
    }
}
