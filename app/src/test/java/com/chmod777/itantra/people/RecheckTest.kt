package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.PersonCardFrame
import com.chmod777.itantra.protocol.PersonCodeFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosAcceptFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.protocol.SosStateFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.LinkSlot
import com.chmod777.itantra.rules.LinkSlots
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.NetworkingCore
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.NearbyPhone
import com.chmod777.itantra.sos.SosEvent
import com.chmod777.itantra.sos.SosShared
import com.chmod777.itantra.sos.SosWorld
import com.chmod777.itantra.sos.signedOffer
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryDtnStore
import com.chmod777.itantra.testing.InMemoryPeerLink
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import com.chmod777.itantra.transport.ConnectionRolePolicy
import com.chmod777.itantra.transport.LinkRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Second look at the attacks. Every test states what must hold, and fails while it does not. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecheckTest {
    private fun world(people: Boolean = true, block: suspend TestScope.(SosWorld) -> Unit) = runTest { block(SosWorld(this, withPeople = people)) }

    private fun SosWorld.Phone.show(): String { people.startShowing(); return people.code.value!! }
    private fun SosWorld.Phone.to(peer: SosWorld.Phone) = live.single { it.peer === peer }

    /** Only what the attacker wants to say goes out. The real app in the harness would answer honestly. */
    private suspend fun SosWorld.Phone.says(peer: SosWorld.Phone, vararg frames: ProtocolFrame) {
        losesFrames = false
        frames.forEach { to(peer).sendFrame(it) }
        losesFrames = true
    }

    // ---------------------------------------------------------------- a helper who never comes

    @Test
    fun `leaving and accepting again in one breath does not start the time limits afresh`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        w.phone("rescuer")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = SosShared.bytes(asker.mine!!.sosIdHex)
        w.accept(bot, asker)
        var covered = 0
        var offered = 0
        repeat(30 * 60) { second ->
            if (second % 120 == 0) {
                bot.says(asker, SosSimpleFrame(FrameType.SOS_END, id), SosAcceptFrame(id, ByteArray(32)))
            }
            w.run(1)
            if (asker.mine!!.help == HelpState.COMING) covered++
            // The same condition as in AskerActions, where "Ask other people" is.
            if (asker.mine!!.helperSinceMs?.let { w.clock.elapsedMs() - it >= PlanConfig.DEFAULT.offerOthersMs } == true) offered++
        }
        assertTrue("covered for $covered s of 1800, and 'Ask other people' was offered for $offered s", covered <= 21 * 60 && offered > 0)
    }

    @Test
    fun `a helper released at the limit cannot take the place again at once`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        w.phone("rescuer")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = SosShared.bytes(asker.mine!!.sosIdHex)
        w.accept(bot, asker)
        var covered = 0
        repeat(40 * 60) { second ->
            if (second % 60 == 0) bot.says(asker, SosSimpleFrame(FrameType.SOS_GOING, id))
            // The moment it is told that the place is free, it accepts again.
            if (asker.mine!!.help == HelpState.NOBODY) bot.says(asker, SosAcceptFrame(id, ByteArray(32)))
            w.run(1)
            if (asker.mine!!.help == HelpState.COMING) covered++
        }
        assertTrue("covered for $covered s of 2400", covered <= 21 * 60)
    }

    @Test
    fun `asking other people is not undone by the same phone under a new key`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        val rescuer = w.phone("rescuer")
        asker.sos.startSos(null, "en")
        w.run(2)
        val hex = asker.mine!!.sosIdHex
        w.accept(bot, asker)
        w.run(170)
        bot.sos.stillGoing(hex)
        w.run(130)
        asker.sos.askLoudlyAgain()
        bot.restart()
        w.run(2)
        bot.says(asker, SosAcceptFrame(SosShared.bytes(hex), ByteArray(32)))
        w.run(8) // A person needs a few seconds to look at the phone.
        rescuer.sos.accept(hex)
        w.run(3)
        assertEquals(IncomingSos.Phase.ACTIVE, rescuer.list.single().phase)
    }

    @Test
    fun `the only person near is not turned away after others were asked`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        val hex = asker.mine!!.sosIdHex
        w.accept(helper, asker)
        w.run(170)
        helper.sos.stillGoing(hex)
        w.run(130)
        asker.sos.askLoudlyAgain()
        w.run(10)
        helper.sos.accept(hex)
        w.run(4 * 60)
        assertEquals("${helper.list.single().phase}, could not reach: ${helper.list.single().couldNotReach}", HelpState.COMING, asker.mine!!.help)
    }

    // ---------------------------------------------------------------- faked signals

    @Test
    fun `faked ordinary phones do not keep a connected real phone from being asked`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper", signalDbm = -60)
        repeat(400) { asker.fakeSignals += NearbyPhone("%016x".format(it), -30, SosReceiving.NORMAL) }
        w.link(helper, asker) // Already connected, as phones in range normally are.
        asker.sos.startSos(null, "en")
        w.run(15 * 60)
        assertTrue("never asked in 15 minutes", helper.offersFrom(asker) > 0)
    }

    @Test
    fun `a faked signal in the name of a connected phone does not keep it from being asked`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper", SosReceiving.FIRST_RESPONDER)
        w.link(helper, asker)
        asker.fakeSignals += NearbyPhone(helper.shortId, -50, SosReceiving.OFF)
        asker.sos.startSos(null, "en")
        w.run(15 * 60)
        assertTrue("never asked in 15 minutes", helper.offersFrom(asker) > 0)
    }

    @Test
    fun `a faked signal cannot take the card and the alarm away`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper", SosReceiving.FIRST_RESPONDER)
        asker.sos.startSos(null, "en")
        w.run(2)
        // The same condition as in AlertCenter.showSosCard: with nobody left in it, card and alarm stop.
        fun needing() = helper.list.count { it.phase == IncomingSos.Phase.OFFERED && it.needsSomeone }
        assertEquals(1, needing())
        w.autoConnect = false
        w.unlink(asker, helper)
        helper.fakeSignals += NearbyPhone(asker.shortId, -50, SosReceiving.NORMAL, sosOpen = true, help = HelpState.HERE)
        w.run(3)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        assertEquals(1, needing())
    }

    @Test
    fun `a faked signal cannot swallow the call for help when a helper really drops out`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = SosShared.bytes(asker.mine!!.sosIdHex)
        asker.to(helper).sendFrame(SosStateFrame(id, HelpState.COMING))
        w.run(1)
        w.autoConnect = false
        w.unlink(asker, helper)
        fun fake(help: HelpState) {
            helper.fakeSignals.clear()
            helper.fakeSignals += NearbyPhone(asker.shortId, -50, SosReceiving.NORMAL, true, help)
            w.run(1)
        }
        fake(HelpState.NOBODY)
        fake(HelpState.COMING)
        fake(HelpState.NOBODY)
        val before = helper.count<SosEvent.NeedsHelpAgain>()
        w.link(asker, helper) // Now the sender's own phone says that nobody is coming.
        w.run(1)
        assertEquals(HelpState.NOBODY, helper.list.single().help)
        assertTrue("no ring when the helper really dropped out", helper.count<SosEvent.NeedsHelpAgain>() > before)
    }

    // ---------------------------------------------------------------- floods and places

    @Test
    fun `a flood that goes on does not hide a real SOS`() = world(people = false) { w ->
        val me = w.phone("me", SosReceiving.FIRST_RESPONDER)
        val flooder = w.phone("flooder", SosReceiving.OFF)
        // Three false SOS a second, on a new connection every two seconds.
        backgroundScope.launch {
            var n = 0
            while (true) {
                if (n++ % 6 == 0) {
                    flooder.restart()
                    w.link(me, flooder)
                }
                me.to(flooder).let { me.sos.onFrame(it, signedOffer(it.handshakeHash)) }
                delay(333)
            }
        }
        w.run(60)
        val asker = w.phone("asker")
        asker.sos.startSos(null, "en")
        w.run(10 * 60)
        assertTrue("${me.offersFrom(asker)} offers came and none was shown", me.list.any { it.sosIdHex == asker.mine!!.sosIdHex })
    }

    @Test
    fun `silent phones do not hold every connection of someone who needs help`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bots = (1..6).map { w.phone("bot $it", SosReceiving.FIRST_RESPONDER).also { b -> b.losesFrames = true } }
        bots.forEach { w.link(it, asker) }
        asker.sos.startSos(null, "en")
        w.run(8)
        val open = asker.live.map { LinkSlot(it.peerShortIdHex, sos = true, keep = it.peerShortIdHex in asker.kept, openForMs = 8_000) }
        assertTrue(LinkSlots(PlanConfig.DEFAULT).forSos(open) is LinkSlots.Decision.OpenAfterDropping)
    }

    @Test
    fun `a few throwaway phones cannot use up the codes of a real helper`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = SosShared.bytes(asker.mine!!.sosIdHex)
        repeat(5) {
            repeat(6) {
                bot.says(asker, SosAcceptFrame(id, ByteArray(32)), SosSimpleFrame(FrameType.SOS_END, id))
            }
            bot.restart()
            w.run(40)
        }
        bot.walkAway(asker)
        val helper = w.phone("helper")
        w.run(60)
        w.accept(helper, asker)
        w.run(3)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertNotNull("no code for the real helper", asker.mine!!.shortAuthString)
    }

    @Test
    fun `strangers who claim someone's short ID do not lock that phone out`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val config = ProtocolConfig.DEFAULT
        val clock = FakeClock()
        fun core(name: String) = NetworkingCore(
            scope, DtnNode(LocalIdentity.generate(name), InMemoryTrustedContactStore(), InMemoryDtnStore(), clock, config), config, clock,
            MetricsSink.NONE, emptyList(), NoiseStaticKey.generate(), PeerCapabilities(config.protocolMajor, 0),
        )
        try {
            val me = core("me")
            val askerId = ByteArray(8) { 5 } // In the air for everyone to read.
            repeat(config.noiseHandshakesPerPeerPerMinute) {
                val (stranger, mine) = InMemoryPeerLink.pair(askerId, ByteArray(8) { 9 }, config, attPayloadBytes = 200, initiatorDevice = "stranger")
                val job = me.attach(mine)
                stranger.close()
                withTimeoutOrNull(5_000) { job.join() }
            }
            val (a, b) = InMemoryPeerLink.pair(askerId, ByteArray(8) { 9 }, config, attPayloadBytes = 200)
            core("asker").attach(a)
            me.attach(b)
            withTimeoutOrNull(5_000) { while (me.sessions.value.isEmpty()) delay(10) }
            assertEquals(1, me.sessions.value.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a second phone under the same short ID stands beside the first, and only the same phone takes its place`() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val config = ProtocolConfig.DEFAULT
        val clock = FakeClock()
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        val feature = object : com.chmod777.itantra.session.SessionFeature {
            override val frameTypes = emptySet<FrameType>()
            override suspend fun onFrame(handle: com.chmod777.itantra.session.SessionHandle, frame: ProtocolFrame) = Unit
            override fun onSessionOpened(handle: com.chmod777.itantra.session.SessionHandle) { seen += "open ${handle.peerSessionKey}" }
            override fun onSessionClosed(handle: com.chmod777.itantra.session.SessionHandle) { seen += "close ${handle.peerSessionKey}" }
        }
        fun core(name: String, features: List<com.chmod777.itantra.session.SessionFeature> = emptyList()) = NetworkingCore(
            scope, DtnNode(LocalIdentity.generate(name), InMemoryTrustedContactStore(), InMemoryDtnStore(), clock, config), config, clock,
            MetricsSink.NONE, features, NoiseStaticKey.generate(), PeerCapabilities(config.protocolMajor, 0),
        )
        try {
            val me = core("me", listOf(feature))
            val real = core("real")
            suspend fun connect(from: NetworkingCore, device: String, opened: Int) {
                val (a, b) = InMemoryPeerLink.pair(ByteArray(8) { 5 }, ByteArray(8) { 9 }, config, attPayloadBytes = 200, initiatorDevice = device)
                from.attach(a)
                me.attach(b)
                withTimeoutOrNull(5_000) { while (seen.count { it.startsWith("open") } < opened) delay(10) }
            }
            connect(real, "real", 1)
            val first = me.sessionHandles().single()
            connect(core("stranger"), "stranger", 2)
            assertEquals(2, me.sessionHandles().size)
            assertTrue(me.session(first.peerSessionKey) === first)
            connect(real, "real", 3)
            assertEquals(2, me.sessionHandles().size)
            assertTrue(me.session(first.peerSessionKey) !== first)
            val key = first.peerSessionKey
            assertEquals("the old one ends before the new one begins", listOf("open $key", "close $key", "open $key"), seen.filter { key in it }.let { all -> all.filterIndexed { i, line -> i == 0 || line != all[i - 1] } }.take(3))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a stranger who claims a connected phone's short ID does not replace its connection`() {
        val minute = 60_000_000_000L
        // Two incoming links under one short ID, which nobody has proven at this point.
        val decision = ConnectionRolePolicy(ProtocolConfig.DEFAULT)
            .onDuplicate(ByteArray(8) { 1 }, ByteArray(8) { 2 }, LinkRole.RESPONDER, minute, LinkRole.RESPONDER, 2 * minute)
        assertEquals(ConnectionRolePolicy.Duplicate.WAIT_FOR_PROOF, decision)
    }

    // ---------------------------------------------------------------- adding people

    private suspend fun askAs(link: SosWorld.Link, who: LocalIdentity) {
        val signature = who.sign(Domains.PERSON_CARD, byteArrayOf(2) + link.handshakeHash)
        link.sendFrame(PersonCardFrame(PersonCardFrame.Purpose.ASK, ByteArray(0), who.signedCapsule().encode(), signature, ByteArray(0), ByteArray(0)))
    }

    @Test
    fun `one stranger cannot use up everybody's requests`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val pest = w.phone("Pest")
        w.link(pest, asha)
        repeat(10) { askAs(pest.to(asha), LocalIdentity.generate("Someone $it")) }
        w.run(1)
        ravi.people.ask(asha.shortId)
        repeat(30) {
            w.run(60)
            repeat(10) { n -> askAs(pest.to(asha), LocalIdentity.generate("Someone $n")) }
        }
        val told = ravi.people.run { startLooking(); nearby.value.single { it.shortIdHex == asha.shortId }.asked }
        assertTrue("Ravi's phone says $told", asha.people.requests.value.any { it.name == "Ravi" })
    }

    @Test
    fun `whoever photographs a code cannot stop the scan of the person who was meant`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val thief = w.phone("Thief")
        val text = asha.show()
        val code = PersonCode.decode(text).first
        w.link(thief, ravi)
        asha.outOfRange += ravi // The connection to Asha takes a moment.
        ravi.people.onScanned(text)
        w.run(1)
        val link = thief.to(ravi)
        val type = FrameType.PERSON_CODE_REFUSED
        link.sendFrame(PersonCodeFrame(type, code.id, Primitives.hmacSha256(code.secret, Domains.PERSON_CODE, byteArrayOf(type.wire.toByte()), link.handshakeHash, ByteArray(0))))
        asha.outOfRange -= ravi
        w.run(5)
        assertNotNull("${ravi.people.scanState.value}", ravi.contacts.byNodeId(asha.identity.nodeId))
    }

    @Test
    fun `a name with other invisible characters is still pointed out`() {
        val invisible = listOf("\u3164", "\u115F", "\uFFA0", "\uFE0F", "\u034F")
        assertEquals(emptyList<String>(), invisible.filterNot { looksLikeSameName("Ravi", safePersonName("Ravi$it")) }.map { "U+%04X".format(it[0].code) })
    }

    // ---------------------------------------------------------------- blocking

    @Test
    fun `undo does not bring back someone who was blocked in the meantime`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.people.onScanned(asha.show())
        w.run(1)
        asha.people.addedSeen()
        pest.people.onScanned(asha.people.code.value!!)
        w.run(1)
        assertNotNull(asha.people.added.value)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        asha.people.undoAdded()
        assertNull(asha.contacts.byNodeId(pest.identity.nodeId))
    }

    @Test
    fun `a block still holds when the tag was lost with the first connection`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        val tag = pest.tags.let { t -> asha.tags.keyFor(ByteArray(32)).let { t.tagFor(it.publicKey, it.signature, ByteArray(32))!!.toHex() } }
        asha.people.blockPhone(tag)
        w.autoConnect = false
        w.link(pest, asha)
        val real = pest.tags
        pest.tags = BlockTags(null, Primitives.randomBytes(32)) // Stands for the one frame with the tag being lost.
        pest.sos.startSos(null, "en")
        w.run(1)
        w.unlink(pest, asha)
        pest.tags = real
        w.run(5)
        w.link(pest, asha)
        w.run(10 * 60)
        assertEquals(emptyList<String>(), asha.list.filter { it.isOpen }.map { it.sosIdHex })
    }

    @Test
    fun `blocking a contact also stops their SOS when their tag only came later`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        // Added without a tag: an older contact, or the connection ended too soon.
        asha.contacts.upsert(TrustedContact.fromVerifiedCapsule(pest.identity.capsule(), "Pest", 0))
        pest.people.ask(asha.shortId) // Carries the tag.
        w.run(5)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        asha.sos.onBlocksChanged()
        pest.people.ask(asha.shortId) // And here once more.
        w.run(5)
        pest.sos.startSos(null, "en")
        w.run(10)
        assertEquals(0, asha.list.size)
        assertEquals(0, asha.count<SosEvent.Asked>())
    }
}
