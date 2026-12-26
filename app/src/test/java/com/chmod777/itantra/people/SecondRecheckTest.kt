package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.PersonCardFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosAcceptFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.NearbyPhone
import com.chmod777.itantra.sos.SosManager
import com.chmod777.itantra.sos.SosRadio
import com.chmod777.itantra.sos.SosShared
import com.chmod777.itantra.sos.SosWorld
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import com.chmod777.itantra.transport.ConnectionRolePolicy
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The last look, only at what changed after the second review. Every test states what must hold. */
@OptIn(ExperimentalCoroutinesApi::class)
class SecondRecheckTest {
    private fun world(people: Boolean = true, block: suspend TestScope.(SosWorld) -> Unit) = runTest { block(SosWorld(this, withPeople = people)) }
    private fun SosWorld.Phone.to(peer: SosWorld.Phone) = live.single { it.peer === peer }

    // ---------------------------------------------------------------- the helper's time

    /** [awayAt] to [backAt]: no connection. In between, the helper sees "Still going?" and says yes. */
    private suspend fun TestScope.walk(w: SosWorld, awayAt: Int, backAt: Int) {
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        val hex = asker.mine!!.sosIdHex
        w.accept(helper, asker)
        w.run(awayAt)
        helper.walkAway(asker)
        w.run(182 - awayAt)
        assertTrue("the question is on the screen", helper.list.single().stillGoingDueAtMs!! <= w.clock.elapsedMs())
        helper.sos.stillGoing(hex)
        w.run(backAt - 182)
        helper.comeBack(asker)
        w.link(helper, asker)
        repeat(170) {
            w.run(1)
            val seen = helper.list.single()
            val asked = seen.stillGoingDueAtMs?.let { due -> due <= w.clock.elapsedMs() } == true
            if (!asked) assertEquals("sent home ${it + 1} s after coming back, without having been asked again", IncomingSos.Phase.ACTIVE, seen.phase)
        }
    }

    @Test
    fun `a helper who said still going while out of reach is not sent home`() = world(people = false) { w -> walk(w, awayAt = 170, backAt = 200) }

    // ---------------------------------------------------------------- links with a name of their own

    /** One phone, heard as [id], whose connection carries the name that BleLinkManager gives to a second link. */
    private class NamedLink(id: String) : SosRadio {
        val heard = NearbyPhone(id, -50, SosReceiving.NORMAL)
        var connected = true
        var wanted = emptySet<String>()
        val sent = mutableListOf<ProtocolFrame>()
        val handle = object : SessionHandle {
            override val peerSessionKey = "key"
            override val linkId = "ble-s-1"
            override val transportKind = TransportKind.IN_MEMORY_TEST
            override val peerShortIdHex = "$id~ble-s-1"
            override val capabilities = PeerCapabilities(ProtocolConfig.DEFAULT.protocolMajor, PeerCapabilities.flagsFor(SosReceiving.NORMAL))
            override val handshakeHash = ByteArray(32)
            override val openedAtNs = 0L
            override val negotiatedMtu: Int? = null
            override val weCalled = false
            override suspend fun sendFrame(frame: ProtocolFrame) { sent += frame }
            override suspend fun close() = Unit
        }
        override fun nearby() = listOf(heard)
        override fun sessions(): List<SessionHandle> = if (connected) listOf(handle) else emptyList()
        override fun setNeeds(connectTo: Set<String>, keep: Set<String>) { wanted = connectTo }
    }

    private fun TestScope.run(clock: FakeClock, seconds: Int) = repeat(seconds) {
        clock.advance(1_000)
        advanceTimeBy(1_000)
        runCurrent()
    }

    @Test
    fun `a helper whose link had a name of its own is looked for when the link is lost`() = runTest {
        val clock = FakeClock()
        val radio = NamedLink("00000000000000aa")
        val sos = SosManager(backgroundScope, clock, ProtocolConfig.DEFAULT, MetricsSink.NONE, radio)
        sos.startSos(null, "en")
        run(clock, 30)
        sos.onFrame(radio.handle, SosAcceptFrame(SosShared.bytes(sos.outgoing.value!!.sosIdHex), ByteArray(32)))
        run(clock, 1)
        assertEquals(HelpState.COMING, sos.outgoing.value!!.help)
        radio.connected = false
        sos.onSessionClosed(radio.handle)
        run(clock, 3)
        assertTrue("looking for ${radio.wanted}, but in the air it is ${radio.heard.shortIdHex}", radio.heard.shortIdHex in radio.wanted)
    }

    @Test
    fun `someone nearby can be asked also when their link has a name of its own`() = runTest {
        val clock = FakeClock()
        val radio = NamedLink("00000000000000aa")
        val me = LocalIdentity.generate("Asha")
        val people = PeopleManager(
            backgroundScope, clock, MetricsSink.NONE, radio, { me }, { ByteArray(8) },
            InMemoryTrustedContactStore(), BlockStore.InMemory(), BlockTags(ByteArray(8) { 1 }, Primitives.randomBytes(32)),
        )
        people.onSessionOpened(radio.handle)
        people.ask(radio.heard.shortIdHex)
        run(clock, 5)
        assertTrue("nothing was sent to them", radio.sent.isNotEmpty())
    }

    @Test
    fun `a stranger who dials in under a short ID does not end the link this phone has just made to it`() {
        val second = 1_000_000_000L
        val mine = ByteArray(8) { 9 }
        val helper = ByteArray(8) { 1 } // In the air for everyone to read.
        val decision = ConnectionRolePolicy(ProtocolConfig.DEFAULT).onDuplicate(mine, helper, LinkRole.INITIATOR, second, LinkRole.RESPONDER, 3 * second)
        assertEquals(ConnectionRolePolicy.Duplicate.WAIT_FOR_PROOF, decision)
    }

    // ---------------------------------------------------------------- requests

    private suspend fun askAs(link: SosWorld.Link, who: LocalIdentity) {
        val signature = who.sign(Domains.PERSON_CARD, byteArrayOf(2) + link.handshakeHash)
        link.sendFrame(PersonCardFrame(PersonCardFrame.Purpose.ASK, ByteArray(0), who.signedCapsule().encode(), signature, ByteArray(0), ByteArray(0)))
    }

    @Test
    fun `one stranger who reconnects cannot use up everybody's requests`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val pest = w.phone("Pest")
        // Five connections a minute: fewer than one device may make.
        suspend fun pester(minutes: Int) = repeat(minutes * 5) {
            pest.restart()
            w.link(pest, asha)
            repeat(2) { askAs(pest.to(asha), LocalIdentity.generate("Someone")) }
            w.run(12)
        }
        pester(2)
        backgroundScope.launch {
            delay(5_000) // Somewhere between two of the stranger's visits.
            ravi.people.ask(asha.shortId)
        }
        pester(10)
        assertTrue("${asha.people.requests.value.size} waiting", asha.people.requests.value.any { it.name == "Ravi" })
    }
}
