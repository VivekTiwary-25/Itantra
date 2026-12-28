package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.protocol.AppPassFrame
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.PersonBlockTagFrame
import com.chmod777.itantra.protocol.PersonCardFrame
import com.chmod777.itantra.protocol.PersonCodeFrame
import com.chmod777.itantra.protocol.SosBlockTagFrame
import com.chmod777.itantra.sos.SosEvent
import com.chmod777.itantra.sos.SosWorld
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Adding people, blocking and the pass (plan parts 2, 10 and 11), with real engines on both sides. */
@OptIn(ExperimentalCoroutinesApi::class)
class PeopleManagerTest {
    private val issuerSeed = Primitives.randomBytes(32)
    private val passCheck = PassCheck(listOf(Primitives.ed25519PublicKey(issuerSeed)))

    private fun world(block: suspend TestScope.(SosWorld) -> Unit) = runTest { block(SosWorld(this, withPeople = true, passCheck = passCheck)) }

    private fun SosWorld.Phone.names() = contacts.all().map { it.localName }
    private fun SosWorld.Phone.contact(name: String) = contacts.all().single { it.localName == name }
    private fun SosWorld.Phone.show(): String { people.startShowing(); return people.code.value!! }

    // ---------------------------------------------------------------- one scan adds both

    @Test
    fun `one scan adds both people, verified, with the name that came along`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        assertEquals(ScanState.Trying("Asha", slow = false), ravi.people.scanState.value)
        w.run(1)
        assertEquals(listOf("Asha"), ravi.names())
        assertEquals(listOf("Ravi"), asha.names())
        assertEquals(TrustMethod.QR_VERIFIED, ravi.contact("Asha").trustMethod)
        assertEquals(TrustMethod.QR_VERIFIED, asha.contact("Ravi").trustMethod)
        assertEquals("Ravi", asha.people.added.value!!.name)
        assertEquals("Asha", ravi.people.added.value!!.name)
        assertEquals(ScanState.Idle, ravi.people.scanState.value)
    }

    @Test
    fun `both can undo`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        asha.people.undoAdded()
        ravi.people.undoAdded()
        assertEquals(emptyList<String>(), asha.names() + ravi.names())
        assertNull(asha.people.added.value)
    }

    @Test
    fun `a slow connection is said and still tried`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.outOfRange += asha
        ravi.people.onScanned(asha.show())
        w.run(11)
        assertEquals(ScanState.Trying("Asha", slow = true), ravi.people.scanState.value)
        assertEquals(emptyList<String>(), ravi.names())
        ravi.comeBack(asha)
        w.link(ravi, asha)
        w.run(2)
        assertEquals(listOf("Asha"), ravi.names())
        assertEquals(listOf("Ravi"), asha.names())
    }

    @Test
    fun `a code works for one person only`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val thief = w.phone("Thief")
        val code = asha.show()
        ravi.people.onScanned(code)
        w.run(1)
        thief.people.onScanned(code)
        w.run(2)
        assertEquals(ScanState.Failed(ScanState.Why.OLD_OR_USED), thief.people.scanState.value)
        assertEquals(listOf("Ravi"), asha.names())
        assertEquals(emptyList<String>(), thief.names())
        // The screen already shows a fresh code for the next person.
        assertTrue(asha.people.code.value != code)
        thief.people.onScanned(asha.people.code.value!!)
        w.run(2)
        assertEquals(setOf("Ravi", "Thief"), asha.names().toSet())
    }

    @Test
    fun `an old code fails and says so`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val code = asha.show()
        w.run(5 * 60 + 1)
        ravi.people.onScanned(code)
        w.run(2)
        assertEquals(ScanState.Failed(ScanState.Why.OLD_OR_USED), ravi.people.scanState.value)
        assertEquals(emptyList<String>(), asha.names() + ravi.names())
    }

    @Test
    fun `the code on the screen is always fresh enough to use`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        asha.show()
        w.run(60 * 60)
        ravi.people.onScanned(asha.people.code.value!!)
        w.run(2)
        assertEquals(listOf("Ravi"), asha.names())
    }

    @Test
    fun `nonsense, and my own code, are refused at once`() = world { w ->
        val asha = w.phone("Asha")
        asha.people.onScanned("https://example.com")
        assertEquals(ScanState.Failed(ScanState.Why.NOT_A_CODE), asha.people.scanState.value)
        asha.people.onScanned(asha.show())
        assertEquals(ScanState.Failed(ScanState.Why.OWN_CODE), asha.people.scanState.value)
    }

    @Test
    fun `a stranger standing by learns nobody's name from a scan`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val stranger = w.phone("Stranger")
        w.link(ravi, stranger)
        w.link(asha, stranger)
        ravi.people.onScanned(asha.show())
        w.run(2)
        assertEquals(listOf("Asha"), ravi.names())
        val toStranger = (asha.sent + ravi.sent).filter { it.first == "Stranger" }.map { it.second.type }.toSet()
        assertTrue("$toStranger", toStranger.all { it == FrameType.PERSON_CODE_ASK })
    }

    @Test
    fun `a card or an answer caught on one connection is worth nothing on another`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val thief = w.phone("Thief")
        val victim = w.phone("Victim")
        val code = asha.show()
        ravi.people.onScanned(code)
        w.run(1)
        w.link(thief, victim)
        val toVictim = thief.live.single { it.peer === victim }
        val caught = (ravi.sent + asha.sent).map { it.second }.filter { it is PersonCardFrame || it is PersonCodeFrame || it is PersonBlockTagFrame }
        assertTrue(caught.isNotEmpty())
        victim.people.onScanned(asha.people.code.value!!)
        caught.forEach { toVictim.sendFrame(it) }
        w.run(1)
        assertFalse("Ravi" in victim.names())
        assertEquals(emptyList<PersonRequest>(), victim.people.requests.value)
    }

    @Test
    fun `a stranger who was asked cannot ask others in that person's name`() = world { w ->
        val ravi = w.phone("Ravi")
        val thief = w.phone("Thief")
        val victim = w.phone("Victim")
        ravi.people.ask(thief.shortId)
        w.run(1)
        val card = ravi.sent.map { it.second }.filterIsInstance<PersonCardFrame>().single()
        w.link(thief, victim)
        thief.live.single { it.peer === victim }.sendFrame(card)
        w.run(1)
        assertEquals(emptyList<PersonRequest>(), victim.people.requests.value)
    }

    @Test
    fun `knowing the code is needed, not only its number`() = world { w ->
        val asha = w.phone("Asha")
        val thief = w.phone("Thief")
        val (code, _) = PersonCode.decode(asha.show())
        w.link(thief, asha)
        val link = thief.live.single()
        val signature = thief.identity.sign(Domains.PERSON_CARD, byteArrayOf(1) + link.handshakeHash + code.id)
        link.sendFrame(PersonCardFrame(PersonCardFrame.Purpose.SCANNED, code.id, thief.identity.signedCapsule().encode(), signature, ByteArray(32), ByteArray(0)))
        w.run(1)
        assertEquals(emptyList<String>(), asha.names())
    }

    // ---------------------------------------------------------------- a changed key

    @Test
    fun `someone who reinstalled is a new contact and the old one is pointed out`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        val oldId = ravi.contact("Asha").nodeId.toHex()
        asha.reinstall()
        asha.identity = com.chmod777.itantra.identity.LocalIdentity.generate("Asha 2")
        ravi.people.addedSeen()
        ravi.people.onScanned(asha.show())
        w.run(2)
        assertEquals(AddedPerson.Older(oldId, "Asha", samePhone = true), ravi.people.added.value!!.older)
        assertEquals("nothing is replaced silently", 2, ravi.contacts.all().size)
    }

    @Test
    fun `a different phone with a known name is pointed out as only the same name`() = world { w ->
        val ravi = w.phone("Ravi")
        val asha = w.phone("Asha")
        val other = w.phone("asha")
        ravi.people.onScanned(asha.show())
        w.run(1)
        other.people.ask(ravi.shortId)
        w.run(1)
        val request = ravi.people.requests.value.single()
        assertTrue(request.sameNameAsContact)
        ravi.people.accept(request.id)
        w.run(1)
        assertEquals(false, ravi.people.added.value!!.older!!.samePhone)
    }

    // ---------------------------------------------------------------- tapping someone nearby

    @Test
    fun `tapping someone nearby adds both after one yes, not verified`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.ask(asha.shortId)
        w.run(1)
        assertEquals(emptyList<String>(), asha.names() + ravi.names())
        val request = asha.people.requests.value.single()
        assertEquals("Ravi", request.name)
        asha.people.accept(request.id)
        w.run(1)
        assertEquals(TrustMethod.NEARBY, asha.contact("Ravi").trustMethod)
        assertEquals(TrustMethod.NEARBY, ravi.contact("Asha").trustMethod)
        assertEquals(emptyList<PersonRequest>(), asha.people.requests.value)
    }

    @Test
    fun `scanning later upgrades to verified and keeps the user's own name for them`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.ask(asha.shortId)
        w.run(1)
        asha.people.accept(asha.people.requests.value.single().id)
        w.run(1)
        ravi.contacts.rename(asha.identity.nodeId, "Didi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        assertEquals(TrustMethod.QR_VERIFIED, ravi.contact("Didi").trustMethod)
        assertEquals(TrustMethod.QR_VERIFIED, asha.contact("Ravi").trustMethod)
        assertEquals(1, ravi.contacts.all().size)
        // Tapping again never takes the verification away.
        asha.people.ask(ravi.shortId)
        w.run(2)
        assertEquals(TrustMethod.QR_VERIFIED, ravi.contact("Didi").trustMethod)
        assertEquals(TrustMethod.QR_VERIFIED, asha.contact("Ravi").trustMethod)
    }

    @Test
    fun `after an undo, asking again over the same connection works`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.ask(asha.shortId)
        w.run(1)
        asha.people.accept(asha.people.requests.value.single().id)
        w.run(1)
        ravi.people.undoAdded()
        asha.people.undoAdded()
        ravi.people.ask(asha.shortId)
        w.run(1)
        assertEquals("Ravi", asha.people.requests.value.single().name)
    }

    @Test
    fun `someone refused is not told and cannot ask again today, even after a restart`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.people.ask(asha.shortId)
        w.run(1)
        val before = asha.sent.size
        asha.people.decline(asha.people.requests.value.single().id)
        w.run(1)
        assertEquals("nothing is sent", before, asha.sent.size)
        pest.reinstall()
        pest.people.ask(asha.shortId)
        w.run(2)
        assertEquals(emptyList<PersonRequest>(), asha.people.requests.value)
    }

    @Test
    fun `one phone can have only one request open`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        repeat(5) {
            pest.people.ask(asha.shortId)
            w.run(1)
            pest.reinstall()
        }
        assertEquals(1, asha.people.requests.value.size)
    }

    @Test
    fun `a yes without a question adds nobody`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        w.link(pest, asha)
        val link = pest.live.single()
        val signature = pest.identity.sign(Domains.PERSON_CARD, byteArrayOf(3) + link.handshakeHash)
        link.sendFrame(PersonCardFrame(PersonCardFrame.Purpose.YES, ByteArray(0), pest.identity.signedCapsule().encode(), signature, ByteArray(0), ByteArray(0)))
        w.run(1)
        assertEquals(emptyList<String>(), asha.names())
    }

    @Test
    fun `names nearby are shown only between phones that both have the page open`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        val quiet = w.phone("Quiet")
        ravi.people.startLooking()
        w.run(2)
        assertEquals(2, ravi.people.nearby.value.size)
        assertTrue(ravi.people.nearby.value.all { it.name == null })
        asha.people.startLooking()
        w.run(2)
        assertEquals(setOf("Asha", null), ravi.people.nearby.value.map { it.name }.toSet())
        assertTrue("Ravi" in asha.people.nearby.value.map { it.name })
        assertTrue(quiet.sent.none { it.second.type == FrameType.PERSON_NEARBY })
        asha.people.stopLooking()
        w.run(1)
        assertTrue(ravi.people.nearby.value.all { it.name == null })
    }

    // ---------------------------------------------------------------- blocking

    @Test
    fun `a block holds after the other person restarts and reinstalls, for messages and for SOS`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.sos.startSos(null, "en")
        w.run(2)
        val sos = asha.list.single()
        assertNotNull(sos.personKey)
        asha.blocks.block(BlockedPerson("x", "Pest", sos.personKey, null, wasContact = false, 0))
        asha.sos.onBlocksChanged()
        assertEquals(emptyList<Any>(), asha.list)
        val heard = asha.count<SosEvent.Asked>()
        repeat(2) { round ->
            if (round == 0) pest.restart() else pest.reinstall()
            pest.sos.startSos(null, "en")
            w.run(20)
            assertEquals(emptyList<Any>(), asha.list)
            assertEquals("no sound", heard, asha.count<SosEvent.Asked>())
            pest.people.ask(asha.shortId)
            w.run(2)
            assertEquals(emptyList<PersonRequest>(), asha.people.requests.value)
        }
        assertTrue("nothing of it is saved", asha.store.headers.size <= 1)
    }

    @Test
    fun `with the SOS switch off only messages are blocked, and it can be changed at any time`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        val tag = tagOf(pest, asha)
        asha.blocks.block(BlockedPerson("x", "Pest", tag, null, wasContact = false, 0, sos = false))
        assertTrue(asha.blocks.isBlocked(tag))
        pest.sos.startSos(null, "en")
        w.run(3)
        assertEquals(1, asha.list.size)
        asha.sos.accept(asha.list.single().sosIdHex)
        w.run(3)
        assertTrue(pest.mine!!.someoneIsComing)
        pest.people.ask(asha.shortId)
        w.run(2)
        assertEquals("still no messages", emptyList<PersonRequest>(), asha.people.requests.value)
        asha.blocks.setBlocksSos("x", true)
        asha.sos.onBlocksChanged()
        w.run(1)
        assertEquals(emptyList<Any>(), asha.list)
    }

    /** Asha blocks only the messages of Pest, helps Pest, and changes her mind while they are out of reach. */
    private fun TestScope.blockedWhileHelping(w: SosWorld): Pair<SosWorld.Phone, SosWorld.Phone> {
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.blocks.block(BlockedPerson("x", "Pest", tagOf(pest, asha), null, wasContact = false, 0, sos = false))
        pest.sos.startSos(null, "en")
        w.run(3)
        asha.sos.accept(asha.list.single().sosIdHex)
        w.run(3)
        assertTrue(pest.mine!!.someoneIsComing)
        asha.walkAway(pest)
        w.run(2)
        asha.blocks.setBlocksSos("x", true)
        asha.sos.onBlocksChanged()
        return asha to pest
    }

    @Test
    fun `after a restart nobody is told that a helper is coming who left because of a block`() = world { w ->
        val (asha, pest) = blockedWhileHelping(w)
        asha.restart()
        assertFalse(asha.sos.helpingSomeone)
        asha.comeBack(pest)
        w.run(60)
        assertFalse(pest.mine!!.someoneIsComing)
        pest.sos.sendChat(pest.mine!!.sosIdHex, "still there?", "en")
        w.run(2)
        assertEquals("nothing of them is heard", 0, asha.count<SosEvent.ChatLine>())
        assertEquals(emptyList<Any>(), asha.list)
    }

    @Test
    fun `an SOS that ended while its person was blocked is not open again after a restart`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.blocks.block(BlockedPerson("x", "Pest", tagOf(pest, asha), null, wasContact = false, 0, sos = false))
        pest.sos.startSos(null, "en")
        w.run(3)
        assertEquals(1, asha.list.size)
        asha.blocks.setBlocksSos("x", true)
        asha.sos.onBlocksChanged()
        w.run(1)
        pest.sos.cancelSos()
        w.run(3)
        asha.walkAway(pest)
        asha.restart()
        asha.blocks.setBlocksSos("x", false)
        asha.sos.onBlocksChanged()
        w.run(2)
        assertEquals(emptyList<Any>(), asha.list.filter { it.isOpen })
    }

    @Test
    fun `an SOS that was hidden without a tag stays hidden when the tag comes, and after a restart`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.losesFrames = true
        pest.sos.startSos(null, "en")
        w.run(6)
        val sos = asha.list.single()
        assertNull("its phone has said nothing to recognise it by", sos.personKey)
        asha.sos.hideBlocked(sos.sosIdHex)
        val heard = asha.count<SosEvent.Asked>()
        asha.walkAway(pest)
        asha.losesFrames = false
        w.run(2)
        asha.comeBack(pest)
        w.run(20)
        assertEquals(emptyList<Any>(), asha.list)
        asha.restart()
        w.run(20)
        assertEquals(emptyList<Any>(), asha.list)
        assertEquals("no sound", heard, asha.count<SosEvent.Asked>())
    }

    @Test
    fun `whoever is blocked twice is one blocked person, and one tap undoes it`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.people.onScanned(pest.show())
        w.run(1)
        val contact = asha.contacts.all().single()
        val tag = contact.blockTagHex!!
        asha.people.blockContact(contact.nodeId.toHex(), alsoSos = false)
        assertFalse(asha.blocks.blocksSos(tag))
        // Their SOS appears, and it is blocked there.
        asha.people.blockPhone(tag)
        assertTrue(asha.blocks.blocksSos(tag))
        val blocked = asha.blocks.blocked().single()
        assertEquals("Pest", blocked.label)
        asha.people.unblock(blocked.id)
        assertFalse(asha.blocks.blocksSos(tag))
        assertEquals("Pest", asha.contacts.all().single().localName)
    }

    private fun leavesAfterArriving(block: Boolean) = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.blocks.block(BlockedPerson("x", "Pest", tagOf(pest, asha), null, wasContact = false, 0, sos = false))
        pest.sos.startSos(null, "en")
        w.run(3)
        val id = asha.list.single().sosIdHex
        asha.sos.accept(id)
        w.run(3)
        pest.sos.markHelperHere()
        w.run(2)
        asha.walkAway(pest)
        w.run(2)
        if (block) {
            asha.blocks.setBlocksSos("x", true)
            asha.sos.onBlocksChanged()
        } else asha.sos.cannotGo(id)
        asha.restart()
        val ravi = w.phone("Ravi")
        asha.comeBack(pest)
        w.run(120)
        assertNull("nobody is there any more", pest.mine!!.helper)
        assertEquals("and others are asked again", 1, ravi.list.count { it.isOpen })
    }

    @Test
    fun `a helper who had arrived, left out of reach and restarted is not shown as there for ever`() = leavesAfterArriving(block = false)

    @Test
    fun `nor one who left because of a block`() = leavesAfterArriving(block = true)

    /** Pest has an SOS, Asha is marked as arrived and is then out of reach. */
    private suspend fun arrived(w: SosWorld, asha: SosWorld.Phone, pest: SosWorld.Phone): String {
        pest.sos.startSos(null, "en")
        w.run(5)
        val id = asha.list.single().sosIdHex
        asha.sos.accept(id)
        w.run(3)
        pest.sos.markHelperHere()
        w.run(2)
        asha.walkAway(pest)
        w.run(2)
        return id
    }

    @Test
    fun `leaving someone who is out of reach keeps nothing busy`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        val id = arrived(w, asha, pest)
        asha.sos.cannotGo(id)
        w.run(30)
        assertEquals("nobody to look for", emptySet<String>(), asha.wanted)
        asha.restart()
        val ravi = w.phone("Ravi")
        ravi.sos.startSos(null, "en")
        w.run(5)
        repeat(5) { w.unlink(asha, ravi); w.run(20) }
        w.unlink(asha, ravi)
        w.run(5)
        assertEquals("a stranger's SOS has been asked often enough", emptySet<String>(), asha.wanted)
        asha.comeBack(pest)
        w.run(60)
        assertNull("and it is still told", pest.mine!!.helper)
    }

    @Test
    fun `leaving in the last moment of a connection is said again`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        pest.sos.startSos(null, "en")
        w.run(5)
        val id = asha.list.single().sosIdHex
        asha.sos.accept(id)
        w.run(3)
        pest.sos.markHelperHere()
        w.run(2)
        asha.losesFrames = true
        asha.sos.cannotGo(id)
        w.run(2)
        asha.walkAway(pest)
        asha.losesFrames = false
        asha.restart()
        asha.comeBack(pest)
        w.run(60)
        assertNull(pest.mine!!.helper)
    }

    @Test
    fun `whoever left out of reach and changes their mind is the helper again`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        val id = arrived(w, asha, pest)
        asha.sos.cannotGo(id)
        asha.restart()
        w.run(2)
        asha.sos.accept(id)
        asha.comeBack(pest)
        w.run(30)
        assertNotNull(pest.mine!!.helper)
        assertEquals("both see the same", "ACTIVE", asha.list.single { it.isOpen }.phase.name)
    }

    @Test
    fun `an SOS hidden without a tag tells later too that its helper left`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest").also { it.phoneId = null; it.restart() }
        val id = arrived(w, asha, pest)
        asha.sos.hideBlocked(id)
        asha.restart()
        asha.comeBack(pest)
        w.run(60)
        assertNull(pest.mine!!.helper)
        assertEquals("and it stays hidden", emptyList<Any>(), asha.list.filter { it.isOpen })
    }

    @Test
    fun `two contacts on one phone both come back when the block is undone`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.people.onScanned(pest.show())
        w.run(1)
        val first = asha.contacts.all().single()
        val second = TrustedContact.fromVerifiedCapsule(LocalIdentity.generate("Pest 2").capsule(), "Pest 2", 5, TrustMethod.NEARBY, first.blockTagHex, realApp = false)
        asha.contacts.upsert(second)
        asha.people.blockContact(first.nodeId.toHex(), alsoSos = false)
        asha.people.blockContact(second.nodeId.toHex(), alsoSos = true)
        assertTrue(asha.blocks.blocked().all { it.sos })
        asha.people.unblock(second.nodeId.toHex())
        assertEquals("one phone, one block", emptyList<BlockedPerson>(), asha.blocks.blocked())
        assertEquals(setOf("Pest", "Pest 2"), asha.contacts.all().map { it.localName }.toSet())
    }

    @Test
    fun `an open SOS goes as soon as the phone of a blocked contact says how to recognise it`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.people.onScanned(pest.show())
        w.run(1)
        val c = asha.contacts.all().single()
        asha.blocks.block(BlockedPerson(c.nodeId.toHex(), "Pest", null, c, wasContact = true, 0))
        asha.contacts.remove(c.nodeId)
        pest.sos.startSos(null, "en")
        w.run(3)
        assertEquals("nothing tells yet that it is theirs", 1, asha.list.size)
        pest.people.ask(asha.shortId)
        w.run(3)
        assertNotNull(asha.blocks.blocked().single().tagHex)
        assertEquals(emptyList<Any>(), asha.list)
    }

    @Test
    fun `a contact whose phone was blocked as a stranger's is one blocked person too`() = world { w ->
        val asha = w.phone("Asha")
        val pest = w.phone("Pest")
        asha.people.onScanned(pest.show())
        w.run(1)
        val contact = asha.contacts.all().single()
        val tag = contact.blockTagHex!!
        asha.blocks.block(BlockedPerson(tag, "Someone who sent an SOS", tag, null, wasContact = false, 0))
        asha.people.blockContact(contact.nodeId.toHex())
        assertEquals("Pest", asha.blocks.blocked().single().label)
    }

    @Test
    fun `the blocked person is not told and their SOS goes on to others`() = world { w ->
        val pest = w.phone("Pest")
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        asha.blocks.block(BlockedPerson("x", "Pest", tagOf(pest, asha), null, wasContact = false, 0))
        pest.sos.startSos(null, "en")
        w.run(3)
        assertEquals(1, ravi.list.size)
        assertEquals(0, asha.list.size)
        // Both phones answer in the same way.
        assertEquals(ravi.sent.map { it.second.type }.distinct(), asha.sent.map { it.second.type }.distinct())
        assertEquals(2, pest.mine!!.askedCount)
    }

    @Test
    fun `a block can be undone`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        val id = asha.contact("Ravi").nodeId.toHex()
        asha.people.blockContact(id)
        assertEquals(emptyList<String>(), asha.names())
        ravi.sos.startSos(null, "en")
        w.run(5)
        assertEquals("the block also covers SOS", emptyList<Any>(), asha.list)
        asha.people.unblock(id)
        asha.sos.onBlocksChanged()
        assertEquals(listOf("Ravi"), asha.names())
        assertEquals(TrustMethod.QR_VERIFIED, asha.contact("Ravi").trustMethod)
        assertEquals(1, asha.list.size)
    }

    @Test
    fun `an SOS without a tag is still shown, after a short wait`() = world { w ->
        val asker = w.phone("Asker").also { it.phoneId = null; it.restart() }
        val helper = w.phone("Helper")
        asker.sos.startSos(null, "en")
        w.run(1)
        assertEquals("not yet", 0, helper.count<SosEvent.Asked>())
        w.run(3)
        assertEquals(1, helper.list.size)
        assertEquals(1, helper.count<SosEvent.Asked>())
    }

    @Test
    fun `an SOS with a tag is shown within a second`() = world { w ->
        val asker = w.phone("Asker")
        val helper = w.phone("Helper")
        asker.sos.startSos(null, "en")
        w.run(1)
        assertEquals(1, helper.count<SosEvent.Asked>())
    }

    @Test
    fun `two receivers get different tags for one phone, and one receiver always the same`() = world { w ->
        val asker = w.phone("Asker")
        val a = w.phone("A")
        val b = w.phone("B")
        val first = tagOf(asker, a)
        assertTrue(first != tagOf(asker, b))
        asker.reinstall()
        assertEquals(first, tagOf(asker, a))
    }

    @Test
    fun `nobody can collect tags with someone else's key`() = world { w ->
        val asker = w.phone("Asker")
        val owner = w.phone("Owner")
        val seen = owner.tags.keyFor(ByteArray(32) { 1 })
        assertNull(asker.tags.tagFor(seen.publicKey, seen.signature, ByteArray(32) { 2 }))
        assertNull("nor my own", asker.tags.keyFor(ByteArray(32)).let { asker.tags.tagFor(it.publicKey, it.signature, ByteArray(32)) })
    }

    @Test
    fun `phones that only connect get no tag`() = world { w ->
        val a = w.phone("A")
        val b = w.phone("B")
        w.link(a, b)
        w.run(60)
        assertTrue((a.sent + b.sent).none { it.second is SosBlockTagFrame || it.second is PersonBlockTagFrame })
    }

    private fun tagOf(sender: SosWorld.Phone, receiver: SosWorld.Phone): String {
        val channel = Primitives.randomBytes(32)
        val key = receiver.tags.keyFor(channel)
        return sender.tags.tagFor(key.publicKey, key.signature, channel)!!.toHex()
    }

    // ---------------------------------------------------------------- the pass

    private fun ecKey(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }

    private fun issue(key: KeyPair, lastDay: Long = 1_000_000, seed: ByteArray = issuerSeed): ByteArray {
        val body = "iTP1".toByteArray() + Primitives.sha256(Primitives.ed25519PublicKey(seed)).copyOf(4) + Primitives.randomBytes(16) +
            ByteBuffer.allocate(4).putInt(lastDay.toInt()).array() + PassCheck.rawKey(key.public)
        return body + Primitives.ed25519Sign(seed, Domains.PASS_ISSUED, body)
    }

    private fun holder(key: KeyPair, bytes: ByteArray) = object : PassHolder {
        override val pass = bytes
        override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(data); sign() }
    }

    @Test
    fun `a contact whose app gets its pass later is marked when they write directly`() = world { w ->
        val asha = w.phone("Asha")
        val ravi = w.phone("Ravi")
        ravi.people.onScanned(asha.show())
        w.run(1)
        assertFalse(ravi.contact("Asha").realApp)
        ravi.people.onHeardFrom(ravi.contact("Asha"), ravi.sessions().single().peerSessionKey)
        assertFalse(ravi.contact("Asha").realApp)
        w.unlink(ravi, asha)
        asha.pass = ecKey().let { holder(it, issue(it)) }
        w.link(ravi, asha)
        w.run(2)
        ravi.people.onHeardFrom(ravi.contact("Asha"), ravi.sessions().single().peerSessionKey)
        assertTrue(ravi.contact("Asha").realApp)
        assertEquals(TrustMethod.QR_VERIFIED, ravi.contact("Asha").trustMethod)
    }

    @Test
    fun `a real app is recognised on both sides and an app without a pass is not`() = world { w ->
        val asker = w.phone("Asker").also { p -> ecKey().let { p.pass = holder(it, issue(it)) } }
        val helper = w.phone("Helper")
        asker.sos.startSos(null, "en")
        w.run(2)
        assertTrue(helper.list.single().realApp)
        w.accept(helper, asker)
        w.run(1)
        assertFalse(asker.mine!!.helperRealApp)
    }

    @Test
    fun `a copied pass, a foreign issuer, an expired pass and my own pass sent back are all refused`() {
        val channel = Primitives.randomBytes(32)
        val key = ecKey()
        val good = holder(key, issue(key))
        fun real(pass: ByteArray, proof: ByteArray, own: ByteArray? = null, now: Long = 0, on: ByteArray = channel, check: PassCheck = passCheck) = check.isReal(pass, proof, on, theyCalled = true, now, own)
        val proof = good.sign(PassCheck.proofBytes(channel, true))
        assertTrue(real(good.pass, proof))
        assertFalse("copied pass, other key", real(good.pass, holder(ecKey(), good.pass).sign(PassCheck.proofBytes(channel, true))))
        assertFalse("proof from another connection", real(good.pass, proof, on = Primitives.randomBytes(32)))
        assertFalse("sent back to its owner", real(good.pass, proof, own = good.pass))
        assertFalse("another issuer", issue(key, seed = Primitives.randomBytes(32)).let { real(it, proof) })
        assertFalse("changed", real(good.pass.copyOf().also { it[30] = (it[30] + 1).toByte() }, proof))
        assertFalse("cut short", real(good.pass.copyOf(100), proof))
        val old = issue(key, lastDay = 20_000)
        val dayAfter = 20_001L * 24 * 60 * 60_000
        assertFalse("run out", real(old, proof, now = dayAfter))
        assertTrue("a clock from before this build is wrong, and the date is ignored", real(old, proof, now = dayAfter, check = PassCheck(listOf(Primitives.ed25519PublicKey(issuerSeed)), builtWallMs = dayAfter * 2)))
        assertFalse("a build without an issuer accepts nothing", real(good.pass, proof, check = PassCheck(emptyList())))
    }

    @Test
    fun `the pass is never sent before the encrypted connection, and only once per connection`() = world { w ->
        val a = w.phone("A").also { p -> ecKey().let { p.pass = holder(it, issue(it)) } }
        val b = w.phone("B")
        w.run(5)
        assertEquals(0, a.sent.size)
        w.link(a, b)
        w.run(60)
        assertEquals(1, a.sent.count { it.second is AppPassFrame })
    }
}
