package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.AppPassFrame
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.PersonCardFrame
import com.chmod777.itantra.protocol.PersonCodeFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.PersonSimpleFrame
import com.chmod777.itantra.protocol.PersonBlockTagFrame
import com.chmod777.itantra.protocol.PersonNearbyFrame
import com.chmod777.itantra.protocol.SosCancelFrame
import com.chmod777.itantra.protocol.SosResumeFrame
import com.chmod777.itantra.protocol.SosStateFrame
import com.chmod777.itantra.protocol.SosCodeFrame
import com.chmod777.itantra.protocol.SosBlockTagFrame
import com.chmod777.itantra.protocol.SosAcceptFrame
import com.chmod777.itantra.protocol.SosChatFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.protocol.SosSyncFrame
import com.chmod777.itantra.protocol.SosWordsFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.NetworkingCore
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.NearbyPhone
import com.chmod777.itantra.sos.SosEvent
import com.chmod777.itantra.sos.SosShared
import com.chmod777.itantra.sos.SosTrustState
import com.chmod777.itantra.sos.SosWorld
import com.chmod777.itantra.sos.signedOffer
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryDtnStore
import com.chmod777.itantra.testing.InMemoryPeerLink
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import com.chmod777.itantra.transport.SlidingWindowLimiter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Collections

/** Attacks on adding people, blocking, the pass and SOS. Every test states what must hold. */
@OptIn(ExperimentalCoroutinesApi::class)
class AttackTest {
    private val issuerSeed = Primitives.randomBytes(32)
    private val passCheck = PassCheck(listOf(Primitives.ed25519PublicKey(issuerSeed)))

    private fun world(people: Boolean = true, metrics: MetricsSink = MetricsSink.NONE, block: suspend TestScope.(SosWorld) -> Unit) =
        runTest { block(SosWorld(this, withPeople = people, passCheck = passCheck, metrics = metrics)) }

    private fun SosWorld.Phone.show(): String { people.startShowing(); return people.code.value!! }
    private fun SosWorld.Phone.to(peer: SosWorld.Phone) = live.single { it.peer === peer }
    private fun SosWorld.Phone.trustIn(other: SosWorld.Phone) = contacts.byNodeId(other.identity.nodeId)?.trustMethod
    private fun SosWorld.Phone.texts() = list.single().chat.map { it.text }

    // ---------------------------------------------------------------- adding people

    @Test
    fun `whoever photographs the code first does not become verified under someone else's name`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val thief = w.phone("Thief").also { it.identity = LocalIdentity.generate("Ravi") }
        val code = asha.show()
        thief.people.onScanned(code)
        w.run(1)
        ravi.people.onScanned(code)
        w.run(2)
        assertNotEquals(TrustMethod.QR_VERIFIED, asha.trustIn(thief))
    }

    @Test
    fun `a homemade code cannot make someone verified who took no part`() = world { w ->
        val asha = w.phone("Asha")
        val thief = w.phone("Thief")
        val ravi = LocalIdentity.generate("Ravi") // Far away. Every contact of Ravi has this card.
        asha.contacts.upsert(TrustedContact.fromVerifiedCapsule(ravi.capsule(), "Ravi", 0, TrustMethod.NEARBY))
        val secret = Primitives.randomBytes(PersonCode.SECRET_BYTES)
        val code = PersonCode(ravi.signedCapsule(), secret, SosShared.bytes(thief.shortId))
        asha.people.onScanned(code.encode())
        w.run(1)
        val link = thief.to(asha)
        val type = FrameType.PERSON_CODE_DONE
        link.sendFrame(PersonCodeFrame(type, code.id, Primitives.hmacSha256(secret, Domains.PERSON_CODE, byteArrayOf(type.wire.toByte()), link.handshakeHash, ByteArray(0))))
        w.run(1)
        assertEquals(TrustMethod.NEARBY, asha.contacts.byNodeId(ravi.nodeId)!!.trustMethod)
    }

    @Test
    fun `a blocked person does not come back as a contact by photographing a code`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.people.onScanned(asha.show())
        w.run(1)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        pest.people.onScanned(asha.people.code.value!!)
        w.run(2)
        assertNull(asha.trustIn(pest))
    }

    @Test
    fun `a blocked phone that reinstalled does not come back unnoticed by photographing a code`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.people.onScanned(asha.show())
        w.run(1)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        asha.people.addedSeen()
        pest.reinstall()
        pest.people.onScanned(asha.people.code.value!!)
        w.run(2)
        val back = asha.contacts.byNodeId(pest.identity.nodeId)
        assertTrue("a contact with a blocked tag", back == null || asha.people.added.value?.older != null)
    }

    @Test
    fun `a blocked contact cannot tell by tapping`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val pest = w.phone("Pest")
        ravi.people.onScanned(asha.show())
        w.run(1)
        pest.people.onScanned(asha.people.code.value!!)
        w.run(1)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        asha.sent.clear()
        ravi.people.ask(asha.shortId)
        pest.people.ask(asha.shortId)
        w.run(5)
        fun answers(name: String) = asha.sent.filter { it.first == name }.map { it.second.type }
        assertTrue(FrameType.PERSON_CARD in answers("Ravi"))
        assertEquals("both are answered in the same way", answers("Ravi"), answers("Pest"))
    }

    private suspend fun askAs(link: SosWorld.Link, who: LocalIdentity) {
        val signature = who.sign(Domains.PERSON_CARD, byteArrayOf(2) + link.handshakeHash)
        link.sendFrame(PersonCardFrame(PersonCardFrame.Purpose.ASK, ByteArray(0), who.signedCapsule().encode(), signature, ByteArray(0), ByteArray(0)))
    }

    @Test
    fun `one connection cannot use up every place for requests`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val pest = w.phone("Pest")
        w.link(pest, asha)
        repeat(3) {
            repeat(10) { askAs(pest.to(asha), LocalIdentity.generate("Someone $it")) }
            w.run(61)
        }
        pest.walkAway(asha)
        w.run(10 * 60)
        ravi.people.ask(asha.shortId)
        w.run(5)
        assertTrue("${asha.people.requests.value.size} waiting", asha.people.requests.value.any { it.name == "Ravi" })
    }

    @Test
    fun `a name that only looks the same is still pointed out`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.contacts.upsert(TrustedContact.fromVerifiedCapsule(LocalIdentity.generate("Ravi").capsule(), "Ravi", 0))
        w.link(pest, asha)
        askAs(pest.to(asha), LocalIdentity.generate("Ravi\u200B"))
        w.run(1)
        assertTrue(asha.people.requests.value.single().sameNameAsContact)
    }

    @Test
    fun `undo after scanning a known person again does not delete them`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        asha.people.addedSeen()
        ravi.people.onScanned(asha.people.code.value!!)
        w.run(1)
        assertNotNull(asha.people.added.value)
        asha.people.undoAdded()
        assertEquals(TrustMethod.QR_VERIFIED, asha.trustIn(ravi))
    }

    @Test
    fun `someone who passes everything on between two people gains nothing`() = world { w ->
        val asha = w.phone("Asha").also { it.pass = holder() }
        val ravi = w.phone("Ravi").also { it.pass = holder() }
        val thief = w.phone("Thief")
        asha.outOfRange += ravi
        w.autoConnect = false
        w.link(thief, asha)
        w.link(thief, ravi)
        ravi.people.onScanned(asha.show())
        ravi.people.ask(thief.shortId)
        asha.sos.startSos(null, "en")
        w.autoConnect = false
        val passed = hashMapOf(asha to 0, ravi to 0)
        repeat(60) {
            for ((from, to) in listOf(asha to ravi, ravi to asha)) {
                val fresh = from.sent.drop(passed.getValue(from)).filter { it.first == "Thief" }.map { it.second }
                passed[from] = from.sent.size
                fresh.forEach { frame ->
                    thief.to(to).sendFrame(frame)
                    thief.to(from).sendFrame(frame) // And straight back, like a mirror.
                }
            }
            w.run(1)
        }
        assertTrue("something was passed on: ${passed.values}", passed.values.all { it >= 3 })
        assertEquals(emptyList<TrustedContact>(), asha.contacts.all() + ravi.contacts.all())
        assertEquals(emptyList<PersonRequest>(), asha.people.requests.value + ravi.people.requests.value)
        assertEquals(emptySet<String>(), asha.people.realAppSessions.value + ravi.people.realAppSessions.value)
        assertEquals(0, ravi.list.size)
        assertEquals(HelpState.NOBODY, asha.mine!!.help)
        val tags = (asha.sent + ravi.sent).map { it.second }.filter { it is SosBlockTagFrame }
        assertTrue("a tag was made with a borrowed key", tags.isEmpty() || ravi.sent.none { it.second is SosBlockTagFrame })
    }

    @Test
    fun `hostile frames in any order take nothing over and break nothing`() = world { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        val pest = w.phone("pest", SosReceiving.OFF)
        asker.sos.startSos(null, "en")
        w.run(3)
        val hex = asker.mine!!.sosIdHex
        val id = SosShared.bytes(hex)
        w.accept(helper, asker)
        asker.people.startLooking()
        val shown = PersonCode.decode(asker.show()).first
        w.link(pest, asker)
        w.link(pest, helper)
        asker.sos.sendChat(hex, "private", "en")
        w.run(1)
        val rnd = java.util.Random(7)
        fun junk(n: Int) = ByteArray(n).also(rnd::nextBytes)
        val simple = listOf(FrameType.SOS_DECLINE, FrameType.SOS_CONFIRM, FrameType.SOS_END, FrameType.SOS_GOING, FrameType.SOS_ARRIVED)
        val codes = listOf(FrameType.PERSON_CODE_ASK, FrameType.PERSON_CODE_SHOWN, FrameType.PERSON_CODE_REFUSED, FrameType.PERSON_CODE_DONE)
        repeat(6_000) { n ->
            if (n % 500 == 499) {
                pest.restart()
                w.link(pest, asker)
                w.link(pest, helper)
            }
            val link = pest.live[rnd.nextInt(pest.live.size)]
            val sequence = if (rnd.nextBoolean()) 0xFFFF_FFFFL else rnd.nextInt(5).toLong()
            link.sendFrame(
                when (rnd.nextInt(15)) {
                    0 -> SosSimpleFrame(simple[rnd.nextInt(simple.size)], id)
                    1 -> SosAcceptFrame(id, junk(32))
                    2 -> SosCodeFrame(id, SosCodeFrame.Step.entries[rnd.nextInt(3)], junk(32))
                    3 -> SosChatFrame(id, sequence, "en", "x")
                    4 -> SosSyncFrame(id, if (rnd.nextBoolean()) 0 else sequence)
                    5 -> SosStateFrame(id, HelpState.entries[rnd.nextInt(4)])
                    6 -> SosResumeFrame(id, junk(32))
                    7 -> SosCancelFrame(id, junk(64))
                    8 -> SosWordsFrame(id, sequence, "xx", null, "x")
                    9 -> SosBlockTagFrame(id, junk(16))
                    10 -> PersonCodeFrame(codes[rnd.nextInt(4)], shown.id, junk(rnd.nextInt(65)))
                    11 -> PersonNearbyFrame(rnd.nextBoolean(), "x")
                    12 -> PersonBlockTagFrame(junk(16))
                    13 -> PersonSimpleFrame(FrameType.PERSON_BLOCK_KEY_ASK)
                    else -> signedOffer(link.handshakeHash)
                },
            )
            if (n % 50 == 0) w.run(1)
        }
        w.run(5)
        assertTrue(asker.scope.isActive && helper.scope.isActive)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        val seen = helper.list.single { it.sosIdHex == hex }
        assertEquals(IncomingSos.Phase.ACTIVE, seen.phase)
        assertEquals(listOf("private"), seen.chat.map { it.text })
        assertEquals(listOf("private"), asker.mine!!.chat.map { it.text })
        assertEquals(emptyList<TrustedContact>(), asker.contacts.all() + helper.contacts.all())
        assertTrue("the chat reached the stranger", (asker.sent + helper.sent).none { it.first == "pest" && it.second is SosChatFrame })
    }

    // ---------------------------------------------------------------- block tags

    @Ignore("A known limit: people who change the app can agree to share a key, and then see the same tag")
    @Test
    fun `two receivers who share one key do not get the same tag`() {
        val phone = BlockTags(ByteArray(8) { 7 }, Primitives.randomBytes(32))
        val shared = Primitives.randomBytes(32)
        fun tagAt(channel: ByteArray) = BlockTags(null, shared).keyFor(channel).let { phone.tagFor(it.publicKey, it.signature, channel)!!.toHex() }
        assertNotEquals(tagAt(Primitives.randomBytes(32)), tagAt(Primitives.randomBytes(32)))
    }

    // ---------------------------------------------------------------- the pass

    private fun holder(): PassHolder {
        val key = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        val body = "iTP1".toByteArray() + Primitives.sha256(Primitives.ed25519PublicKey(issuerSeed)).copyOf(4) + Primitives.randomBytes(16) +
            ByteBuffer.allocate(4).putInt(1_000_000).array() + PassCheck.rawKey(key.public)
        return object : PassHolder {
            override val pass = body + Primitives.ed25519Sign(issuerSeed, Domains.PASS_ISSUED, body)
            override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(data); sign() }
        }
    }

    @Test
    fun `my own pass sent back is refused also after I got a new one`() = world { w ->
        val asha = w.phone("Asha").also { it.pass = holder() }
        val pest = w.phone("Pest")
        w.link(asha, pest)
        w.run(1)
        val mine = asha.sent.map { it.second }.filterIsInstance<AppPassFrame>().single()
        asha.pass = holder()
        pest.to(asha).sendFrame(mine)
        w.run(1)
        assertEquals(emptySet<String>(), asha.people.realAppSessions.value)
    }

    @Test
    fun `a flood of bad passes is not checked one by one`() {
        var checked = 0
        world(metrics = { event, _ -> if (event == "pass_refused") checked++ }) { w ->
            val asha = w.phone("Asha")
            val pest = w.phone("Pest").also { it.pass = holder() }
            w.link(asha, pest)
            repeat(500) { pest.to(asha).sendFrame(AppPassFrame(pest.pass.pass!!, ByteArray(70))) }
            assertTrue("$checked signature checks", checked <= 30)
        }
    }

    // ---------------------------------------------------------------- who may read an SOS chat

    @Test
    fun `a new helper does not see earlier lines after the sender's phone restarts`() = world(people = false) { w ->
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
        w.run(1)
        assertEquals(emptyList<String>(), second.texts())
        asker.restart()
        w.run(5)
        assertEquals(emptyList<String>(), second.texts())
    }

    @Test
    fun `a helper who left and came back does not see what was said to another one`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val first = w.phone("first")
        val second = w.phone("second")
        asker.sos.startSos(null, "en")
        w.run(5)
        val id = asker.mine!!.sosIdHex
        w.accept(first, asker)
        first.sos.cannotGo(id)
        w.run(1)
        w.accept(second, asker)
        asker.sos.sendChat(id, "for the second helper", "en")
        second.sos.cannotGo(id)
        w.run(1)
        w.accept(first, asker)
        w.run(1)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertEquals(emptyList<String>(), first.texts())
    }

    @Test
    fun `an earlier helper cannot make the next one's lines disappear after a restart`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(5)
        val id = asker.mine!!.sosIdHex
        w.accept(bot, asker)
        bot.to(asker).sendFrame(SosChatFrame(SosShared.bytes(id), 5, "en", "x"))
        bot.sos.cannotGo(id)
        w.run(1)
        w.accept(helper, asker)
        helper.sos.sendChat(id, "I am coming", "en")
        w.run(1)
        assertTrue("I am coming" in asker.mine!!.chat.map { it.text })
        asker.restart()
        w.run(5)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        helper.sos.sendChat(id, "I am at the gate", "en")
        w.run(2)
        assertTrue("I am at the gate" in asker.mine!!.chat.map { it.text })
    }

    // ---------------------------------------------------------------- keeping help away

    @Test
    fun `a helper app that only says it is coming cannot keep others away for ever`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = asker.mine!!.sosIdHex
        w.accept(bot, asker)
        repeat(30) {
            w.run(60)
            bot.to(asker).sendFrame(SosSimpleFrame(FrameType.SOS_GOING, SosShared.bytes(id)))
        }
        val rescuer = w.phone("rescuer", SosReceiving.FIRST_RESPONDER)
        asker.sos.askLoudlyAgain()
        w.run(30)
        assertEquals("the person asked for others, loudly", 1, rescuer.offersFrom(asker))
    }

    @Test
    fun `a faked signal cannot take away the button to help`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        assertTrue(helper.list.single().canAccept)
        w.autoConnect = false
        w.unlink(asker, helper)
        helper.fakeSignals += NearbyPhone(asker.shortId, -50, SosReceiving.NORMAL, sosOpen = true, help = HelpState.HERE)
        w.run(3)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        assertTrue(helper.list.single().canAccept)
    }

    @Test
    fun `a flickering faked signal does not ring again and again`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.autoConnect = false
        w.unlink(asker, helper)
        repeat(60) {
            helper.fakeSignals.clear()
            helper.fakeSignals += NearbyPhone(asker.shortId, -50, SosReceiving.NORMAL, true, if (it % 2 == 0) HelpState.COMING else HelpState.NOBODY)
            w.run(1)
        }
        assertTrue("${helper.count<SosEvent.NeedsHelpAgain>()} times in a minute", helper.count<SosEvent.NeedsHelpAgain>() <= 3)
    }

    @Test
    fun `a thousand faked first responders do not crowd out the real phones`() = world(people = false) { w ->
        val asker = w.phone("asker")
        repeat(1_000) { asker.fakeSignals += NearbyPhone("%016x".format(it), -40, SosReceiving.FIRST_RESPONDER) }
        asker.sos.startSos(null, "en")
        w.run(2)
        assertTrue("${asker.wanted.size} connections wanted at once", asker.wanted.size <= 50)
    }

    @Test
    fun `a flood of false SOS does not hide a real one`() = world(people = false) { w ->
        val me = w.phone("me")
        val flooder = w.phone("flooder")
        w.autoConnect = false
        repeat(17) {
            repeat(20) {
                flooder.restart()
                w.link(me, flooder)
                repeat(6) { me.sos.onFrame(me.live.single(), signedOffer(me.live.single().handshakeHash)) }
            }
            w.run(60)
        }
        flooder.walkAway(me)
        w.run(120)
        val asker = w.phone("asker")
        w.autoConnect = true
        asker.sos.startSos(null, "en")
        w.run(180)
        assertTrue("${me.list.size} in the list", me.list.any { it.sosIdHex == asker.mine!!.sosIdHex })
    }

    // ---------------------------------------------------------------- the 6-digit code

    @Test
    fun `one helper cannot use up the codes of the next one`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = asker.mine!!.sosIdHex
        w.accept(bot, asker)
        w.run(1)
        assertNotNull(asker.mine!!.shortAuthString)
        repeat(10) { bot.to(asker).sendFrame(SosAcceptFrame(SosShared.bytes(id), ByteArray(32))) }
        w.run(1)
        bot.sos.cannotGo(id)
        w.run(1)
        w.accept(helper, asker)
        w.run(2)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertNotNull(asker.mine!!.shortAuthString)
        assertEquals(asker.mine!!.shortAuthString, helper.list.single().shortAuthString)
    }

    // ---------------------------------------------------------------- what the fixes must not break

    @Test
    fun `two phones with one code - the user is told, and the first one is no longer called verified`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val other = w.phone("Other")
        val code = asha.show()
        ravi.people.onScanned(code)
        w.run(1)
        assertEquals(TrustMethod.QR_VERIFIED, asha.trustIn(ravi))
        other.people.onScanned(code)
        w.run(1)
        assertEquals(TrustMethod.NEARBY, asha.trustIn(ravi))
        assertTrue(asha.people.added.value!!.twoPhones)
        assertNull(asha.trustIn(other))
        // Meeting again settles it.
        ravi.people.onScanned(asha.people.code.value!!)
        w.run(1)
        assertEquals(TrustMethod.QR_VERIFIED, asha.trustIn(ravi))
    }

    @Test
    fun `someone verified earlier stays verified when a stranger reuses their code`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val other = w.phone("Other")
        ravi.people.onScanned(asha.show())
        w.run(1)
        val second = asha.people.code.value!!
        ravi.people.onScanned(second)
        w.run(1)
        other.people.onScanned(second)
        w.run(1)
        assertEquals(TrustMethod.QR_VERIFIED, asha.trustIn(ravi))
    }

    @Test
    fun `scanning someone the user blocked says so and adds nobody, until the block is lifted`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.people.onScanned(pest.show())
        w.run(1)
        asha.people.blockContact(pest.identity.nodeId.toHex())
        asha.people.onScanned(pest.people.code.value!!)
        w.run(2)
        assertNull(asha.trustIn(pest))
        assertTrue(asha.people.added.value!!.blocked)
        asha.people.undoAdded()
        assertNull(asha.trustIn(pest))
        asha.people.unblock(pest.identity.nodeId.toHex())
        asha.people.onScanned(pest.people.code.value!!)
        w.run(2)
        assertEquals(TrustMethod.QR_VERIFIED, asha.trustIn(pest))
    }

    @Test
    fun `asking others lets a helper go, others come first, and later they may accept again`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val slow = w.phone("slow")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(slow, asker)
        w.run(60)
        asker.sos.askLoudlyAgain()
        w.run(2)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        slow.sos.accept(asker.mine!!.sosIdHex)
        w.run(5)
        assertEquals(HelpState.NOBODY, asker.mine!!.help)
        w.run(130)
        slow.sos.accept(asker.mine!!.sosIdHex)
        w.run(5)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        // With the person: asking loudly must not send them away.
        asker.sos.markHelperHere()
        asker.sos.askLoudlyAgain()
        w.run(5)
        assertEquals(HelpState.HERE, asker.mine!!.help)
    }

    @Test
    fun `nobody who never arrives keeps others away for longer than the limit`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(bot, asker)
        repeat(19) {
            w.run(60)
            bot.sos.stillGoing(asker.mine!!.sosIdHex)
            assertEquals(HelpState.COMING, asker.mine!!.help)
        }
        w.run(70)
        // The place is free for others, and they are asked again, though the 15 minutes from the start are over.
        assertEquals(HelpState.OUT_OF_CONTACT, asker.mine!!.help)
        assertEquals(false, asker.mine!!.quiet)
        val rescuer = w.phone("rescuer")
        w.run(3)
        assertEquals(1, rescuer.offersFrom(asker))
        // Until someone else says yes, a real helper on a long way is not sent home.
        assertEquals(IncomingSos.Phase.ACTIVE, bot.list.single().phase)
        w.accept(rescuer, asker)
        w.run(1)
        assertEquals(HelpState.COMING, asker.mine!!.help)
        assertEquals(IncomingSos.Phase.ACTIVE, rescuer.list.single().phase)
        assertEquals(IncomingSos.Phase.OFFERED, bot.list.single().phase)
    }

    @Test
    fun `a full list makes room by giving up the oldest silent one, never one that is still heard`() = runTest {
        val w = SosWorld(this, plan = PlanConfig(sosListMaxOpen = 3))
        val me = w.phone("me")
        val gone = (1..3).map { w.phone("gone $it") }
        gone.forEach { it.sos.startSos(null, "en"); w.run(3) }
        assertEquals(3, me.list.size)
        val late = w.phone("late")
        late.sos.startSos(null, "en")
        w.run(10)
        assertFalse("all three are still here", me.list.any { it.sosIdHex == late.mine!!.sosIdHex })
        gone[1].walkAway(me)
        w.run(240)
        assertTrue(me.list.any { it.sosIdHex == late.mine!!.sosIdHex && it.isOpen })
        assertEquals(IncomingSos.Phase.LOST, me.list.single { it.sosIdHex == gone[1].mine!!.sosIdHex }.phase)
        assertTrue(me.list.single { it.sosIdHex == gone[0].mine!!.sosIdHex }.isOpen)
        w.accept(me, late)
    }

    @Test
    fun `a match counts only for the code that was on the screen`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val helper = w.phone("helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        w.accept(helper, asker)
        w.run(1)
        val id = asker.mine!!.sosIdHex
        val wrong = if (asker.mine!!.shortAuthString == "000000") "111111" else "000000"
        asker.sos.markNearbyVerified(id, wrong)
        helper.sos.markNearbyVerified(id, wrong)
        assertEquals(SosTrustState.ENCRYPTED_UNVERIFIED, asker.mine!!.trust)
        assertEquals(SosTrustState.ENCRYPTED_UNVERIFIED, helper.list.single().trust)
    }

    @Test
    fun `names in Indian scripts keep their joiners, and invisible characters go`() {
        assertEquals("क्\u200Dष", safePersonName("क्\u200Dष"))
        assertEquals("Ravi", safePersonName("Ra\u200Bvi\uFEFF\u202E"))
        assertTrue(looksLikeSameName("Ravi Kumar", "ravi  kumar\u200D"))
        assertFalse(looksLikeSameName("Ravi", "Rani"))
    }

    // ---------------------------------------------------------------- floods and memory

    @Test
    fun `asking for the chat again and again does not send it every time`() = world(people = false) { w ->
        val asker = w.phone("asker")
        val bot = w.phone("bot")
        asker.sos.startSos(null, "en")
        w.run(2)
        val id = asker.mine!!.sosIdHex
        w.accept(bot, asker)
        repeat(20) { asker.sos.sendChat(id, "line $it", "en") }
        w.run(1)
        asker.sent.clear()
        repeat(300) { bot.to(asker).sendFrame(SosSyncFrame(SosShared.bytes(id), 0)) }
        w.run(1)
        val lines = asker.sent.count { it.second is SosChatFrame }
        assertTrue("$lines lines queued for 300 small frames", lines <= 1_000)
    }

    @Test
    fun `a sender who changes their words all the time does not wear out the storage`() = world(people = false) { w ->
        val me = w.phone("me")
        val flooder = w.phone("flooder")
        flooder.sos.startSos(null, "en")
        w.run(2)
        val id = SosShared.bytes(flooder.mine!!.sosIdHex)
        val before = me.store.saves
        repeat(1_000) { flooder.to(me).sendFrame(SosWordsFrame(id, it + 1L, "en", null, "x")) }
        assertTrue("${me.store.saves - before} writes", me.store.saves - before <= 120)
    }

    @Test
    fun `a limit still holds after many different phones`() {
        val limiter = SlidingWindowLimiter(60_000, 3)
        repeat(4_096) { limiter.tryAcquire("old $it", 0) }
        // An hour later, long after all of those stopped counting.
        assertEquals(3, (1..100).count { limiter.tryAcquire("new", 3_600_000) })
    }

    /** Real connections, one after the other, on real threads, each ended by the stranger straight away. */
    private suspend fun strangersComeAndGo(times: Int, crashes: MutableList<Throwable>): NetworkingCore {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> crashes += e })
        val config = ProtocolConfig.DEFAULT
        fun core(name: String) = NetworkingCore(
            scope, DtnNode(LocalIdentity.generate(name), InMemoryTrustedContactStore(), InMemoryDtnStore(), FakeClock(), config), config, FakeClock(),
            MetricsSink.NONE, emptyList(), NoiseStaticKey.generate(), PeerCapabilities(config.protocolMajor, 0),
        )
        try {
            val me = core("me")
            repeat(times) { n ->
                val (a, b) = InMemoryPeerLink.pair(ByteArray(8) { i -> (n shr (8 * (i % 2))).toByte() }, ByteArray(8) { 99 }, config, attPayloadBytes = 200)
                val stranger = core("stranger").attach(a)
                val mine = me.attach(b)
                withTimeout(10_000) { while (me.sessions.value.isEmpty() && mine.isActive) yield() }
                a.close()
                withTimeout(10_000) { stranger.join(); mine.join() }
            }
            return me
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `connections that ended leave nothing behind`() = runBlocking<Unit> {
        val me = strangersComeAndGo(20, Collections.synchronizedList(mutableListOf()))
        val left = NetworkingCore::class.java.getDeclaredField("handshakeNs").run { isAccessible = true; get(me) as Map<*, *> }
        assertEquals(0, left.size)
    }

    @Test
    fun `a stranger who hangs up at once causes no uncaught exception`() = runBlocking<Unit> {
        val crashes = Collections.synchronizedList(mutableListOf<Throwable>())
        strangersComeAndGo(300, crashes)
        // On a phone the runtime's handler only records these, so the app goes on. It is still an unplanned way out.
        assertEquals("${crashes.firstOrNull()}", 0, crashes.size)
    }
}
