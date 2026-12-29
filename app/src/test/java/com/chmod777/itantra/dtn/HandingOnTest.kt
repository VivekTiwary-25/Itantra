package com.chmod777.itantra.dtn

import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.live.LiveSignal
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.BundleAckFrame
import com.chmod777.itantra.protocol.BundleFrame
import com.chmod777.itantra.protocol.LiveTag
import com.chmod777.itantra.protocol.Priority
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.rules.Carry
import com.chmod777.itantra.session.FrameSink
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryDtnStore
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Messages that go on through phones that do not move. */
class HandingOnTest {
    private val clock = FakeClock()
    private val now = ProtocolConfig.DEFAULT
    /** The rule of version 1.4 and older: only halving copies. */
    private val before = now.copy(handOnWhileUsedBelow = 0.0, handOnLimit = Int.MAX_VALUE)
    private val watching = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun tearDown() = watching.cancel()

    inner class Phone(val name: String, var config: ProtocolConfig = now) {
        val identity = LocalIdentity.generate(name)
        val contacts = InMemoryTrustedContactStore()
        val store = InMemoryDtnStore()
        val events = mutableListOf<DtnEvent>()
        lateinit var node: DtnNode
        /** Messages that were sent to this phone in full, wanted or not. */
        var received = 0

        init { restart() }

        fun restart() {
            node = DtnNode(identity, contacts, store, clock, config)
            val started = node
            watching.launch { started.events.collect { events += it } }
        }

        fun holds(id: ByteArray) = store.bundlesById(id).isNotEmpty()
        fun handedOn(id: ByteArray) = store.bundlesById(id).single().handedOn
        /** How often it took a message to carry it for others. */
        val taken get() = events.count { it is DtnEvent.BundleStored }
        val texts get() = node.deliveredMessages().map { it.text }
        fun state(id: ByteArray) = store.outgoing(id)?.state
    }

    private fun friends(a: Phone, b: Phone) = listOf(a to b, b to a).forEach { (one, other) ->
        val capsule = ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(other.identity.signedCapsule()))
        one.contacts.upsert(TrustedContact.fromVerifiedCapsule(capsule, other.name, 0))
    }

    /** One connection through the real frames, read as 1.4 reads them. What [lost] picks never arrives. */
    private fun meet(a: Phone, b: Phone, rounds: Int = 2, lost: (ProtocolFrame) -> Boolean = { false }) = runBlocking {
        val toA = ArrayDeque<ByteArray>()
        val toB = ArrayDeque<ByteArray>()
        val ea = DtnEncounter(a.node, FrameSink { if (!lost(it)) toB.addLast(it.encode()) }, "key-of-${b.name}", a.config, clock, MetricsSink.NONE)
        val eb = DtnEncounter(b.node, FrameSink { if (!lost(it)) toA.addLast(it.encode()) }, "key-of-${a.name}", b.config, clock, MetricsSink.NONE)
        suspend fun read(phone: Phone, encounter: DtnEncounter, bytes: ByteArray) {
            val frame = ProtocolFrame.decode(bytes, before)
            if (frame is BundleFrame) phone.received++
            assertTrue(encounter.handle(frame))
        }
        repeat(rounds) {
            ea.startRound(force = true)
            eb.startRound(force = true)
            while (toA.isNotEmpty() || toB.isNotEmpty()) {
                toA.removeFirstOrNull()?.let { read(a, ea, it) }
                toB.removeFirstOrNull()?.let { read(b, eb, it) }
                while (ea.serveOne() || eb.serveOne()) Unit
            }
        }
    }

    private fun line(vararg configs: ProtocolConfig) = configs.mapIndexed { i, config -> Phone("p$i", config) }.also { friends(it.first(), it.last()) }
    private fun line(count: Int, config: ProtocolConfig = now) = line(*Array(count) { config })

    /** Only neighbours meet, and nobody walks. The far end first, so that one pass moves a message by one phone. */
    private fun List<Phone>.stand(passes: Int = size) = repeat(passes) { for (i in lastIndex downTo 1) meet(this[i - 1], this[i], rounds = 1) }

    private fun send(from: Phone, to: Phone, text: String = "I am safe", priority: Priority = Priority.NORMAL) =
        from.node.createMessage(to.identity.nodeId, text, "en", priority).bundleId

    // ------------------------------------------------------------------ a line of phones

    @Test
    fun aMessageGetsThroughSixPhonesInALineAndTheReceiptComesBack() {
        val phones = line(6)
        val id = send(phones.first(), phones.last())
        phones.stand(passes = 30)
        assertEquals(listOf("I am safe"), phones.last().texts)
        assertEquals(DeliveryState.DELIVERED, phones.first().state(id))
        assertEquals(listOf(DtnEvent.Arrived(receipt = false, through = 4)), phones.last().events.filterIsInstance<DtnEvent.Arrived>())
        assertEquals(listOf(DtnEvent.Arrived(receipt = true, through = 4)), phones.first().events.filterIsInstance<DtnEvent.Arrived>())
        // One message and one receipt each, and both are gone again.
        phones.drop(1).dropLast(1).forEach { assertEquals("${it.name} took", 2, it.taken) }
        phones.forEach { assertTrue("${it.name} still carries something", it.node.storedBundles().isEmpty()) }
    }

    @Test
    fun withTheRuleOfVersionOneFourItStopsAfterTwoPhones() {
        val phones = line(6, before)
        val id = send(phones.first(), phones.last())
        phones.stand(passes = 30)
        assertEquals(listOf(true, true, true, false, false, false), phones.map { it.holds(id) })
        assertTrue(phones.last().texts.isEmpty())
    }

    @Test
    fun aLineEndsAtTheHopLimit() {
        val most = now.privateHopGuard + 2 // the sender, as many phones as hops, and the receiver
        val reachable = line(most)
        val id = send(reachable.first(), reachable.last())
        reachable.stand(passes = 3 * most)
        assertEquals(1, reachable.last().texts.size)
        assertEquals(DeliveryState.DELIVERED, reachable.first().state(id))

        val tooLong = line(most + 1)
        val lost = send(tooLong.first(), tooLong.last())
        tooLong.stand(passes = 3 * most)
        assertTrue(tooLong.last().texts.isEmpty())
        assertEquals(now.privateHopGuard, tooLong.indexOfLast { it.holds(lost) })
        assertEquals("nobody sends it to a phone that must refuse it", 0, tooLong[now.privateHopGuard + 1].received)
    }

    // ------------------------------------------------------------------ a crowd

    @Test
    fun inACrowdNobodyTakesAMessageTwiceAndNobodyHandsItToMoreThanThree() {
        val crowd = List(30) { Phone("c$it") }
        val receiver = Phone("receiver")
        friends(crowd[0], receiver)
        val id = send(crowd[0], receiver)
        repeat(3) { for (i in crowd.indices) for (j in 0 until i) meet(crowd[i], crowd[j], rounds = 1) }
        assertEquals("the sender does not take its own", 0, crowd[0].received)
        crowd.drop(1).forEach { assertEquals("${it.name} took", 1, it.taken); assertEquals("${it.name} was sent", 1, it.received) }
        crowd.forEach { assertTrue("${it.name} handed on ${it.handedOn(id)}", it.handedOn(id) <= 3) }
        assertEquals("every copy came from somebody", 29, crowd.sumOf { it.handedOn(id) })
        // The receiver gets it from anybody, also from those who have handed it on three times.
        val spent = crowd.first { it.handedOn(id) == 3 }
        meet(spent, receiver)
        crowd.forEach { meet(it, receiver) }
        assertEquals(1, receiver.texts.size)
        assertTrue("whoever hears that it arrived lets go of it", crowd.none { it.holds(id) })
    }

    @Test
    fun theNumberComesFromTheSettingsAndTheReceiverDoesNotCount() {
        val one = now.copy(handOnLimit = 1)
        val sender = Phone("sender", one)
        val receiver = Phone("receiver")
        val others = List(3) { Phone("o$it") }
        friends(sender, receiver)
        val id = send(sender, receiver)
        others.forEach { meet(sender, it) }
        assertEquals(listOf(true, false, false), others.map { it.holds(id) })
        meet(sender, receiver)
        assertEquals(1, receiver.texts.size)
    }

    @Test
    fun theSignalsOfALiveSessionKeepToTheOldBudget() {
        val phones = line(6)
        phones.first().node.sendLiveSignal(phones.last().identity.nodeId, LiveTag(ByteArray(LiveTag.ID_BYTES), LiveSignal.HERE), 60_000)
        phones.stand()
        assertEquals(3, phones.count { it.node.storedBundles().isNotEmpty() })
    }

    // ------------------------------------------------------------------ old and new versions

    @Test
    fun anOlderPhoneCanBeSenderMiddleAndReceiver() {
        for ((name, configs) in mapOf(
            "sender" to arrayOf(before, now, now, now, now, now),
            "middle" to arrayOf(now, now, before, now, now, now),
            "receiver" to arrayOf(now, now, now, now, now, before),
            "both ends" to arrayOf(before, now, now, now, now, before),
        )) for (priority in Priority.entries) {
            val phones = line(*configs)
            val id = send(phones.first(), phones.last(), priority = priority)
            phones.stand(passes = 30)
            assertEquals("1.4 as $name, $priority", listOf("I am safe"), phones.last().texts)
            assertEquals("receipt, 1.4 as $name, $priority", DeliveryState.DELIVERED, phones.first().state(id))
        }
    }

    // ------------------------------------------------------------------ space and battery

    @Test
    fun aboveAQuarterOfTheSpaceTheOldRuleHolds() {
        // A quarter of 8 is 2: what the phones hold already leaves no room for handing on freely.
        for (small in listOf(now.copy(maxStoredBundles = 8), now.copy(maxStoredBytes = 8 * 1_300L))) {
            val phones = line(6, small)
            val far = Phone("far")
            phones.forEach { phone ->
                friends(phone, far)
                repeat(2) { phone.node.createMessage(far.identity.nodeId, "x".repeat(400), "en", Priority.URGENT) }
                // Their own copies are spent, so only the message of this test moves.
                phone.store.allBundles().forEach { phone.store.putBundle(it.copy(copyTokens = 1, handedOn = 3)) }
            }
            val id = send(phones.first(), phones.last())
            phones.stand()
            assertEquals(listOf(true, true, true, false, false, false), phones.map { it.holds(id) })
        }
    }

    @Test
    fun aFullPhoneTakesNothingAndLosesNothingOfItsOwn() {
        val tiny = now.copy(maxStoredBundles = 1)
        val (sender, full, receiver) = line(now, tiny, now)
        val far = Phone("far")
        friends(full, far)
        val own = full.node.createMessage(far.identity.nodeId, "mine", "en").bundleId
        val id = send(sender, receiver)
        meet(sender, full)
        assertTrue(full.holds(own))
        assertTrue(!full.holds(id))
        assertEquals("a refusal does not count", 0, sender.handedOn(id))
        meet(sender, receiver)
        assertEquals(1, receiver.texts.size)
    }

    @Test
    fun withALowBatteryOthersMessagesKeepToTheOldRuleAndNothingNewIsTaken() {
        val phones = line(6)
        val id = send(phones.first(), phones.last())
        phones.stand(passes = 3)
        val tired = phones[3]
        assertTrue(tired.holds(id))
        tired.node.setCarry(Carry.NOTHING_NEW)
        phones.stand()
        assertTrue("with its last copy it waits for the receiver", !phones[4].holds(id))
        val other = send(phones.first(), phones.last(), "second")
        phones.stand()
        assertTrue(!tired.holds(other))
        meet(tired, phones.last())
        assertEquals(listOf("I am safe"), phones.last().texts)
        // Charged again, it goes on.
        tired.node.setCarry(Carry.YES)
        phones.stand(passes = 30)
        assertEquals(setOf("I am safe", "second"), phones.last().texts.toSet())
    }

    // ------------------------------------------------------------------ what goes wrong on the way

    @Test
    fun howOftenItWasHandedOnSurvivesARestart() {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        val others = List(5) { Phone("o$it") }
        friends(sender, receiver)
        val id = send(sender, receiver)
        others.forEach { sender.restart(); meet(sender, it) }
        assertEquals(3, sender.handedOn(id))
        assertEquals(3, others.count { it.holds(id) })
    }

    @Test
    fun aTransferThatBreaksOffDoesNotCountAndTheSamePhoneCanTryAgainAtOnce() {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        val others = List(5) { Phone("o$it") }
        friends(sender, receiver)
        val id = send(sender, receiver)
        repeat(4) { meet(sender, others[0], rounds = 1) { it is BundleFrame } }
        assertEquals(0, sender.handedOn(id))
        assertTrue(!others[0].holds(id))
        sender.restart() // in the middle of it
        others.forEach { meet(sender, it) }
        assertEquals(listOf(true, true, true, false, false), others.map { it.holds(id) })
        assertEquals(3, sender.handedOn(id))
    }

    @Test
    fun aPhoneThatBrokeOffAndStaysAwayHoldsUpTheOthersForOneMinute() {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        val (gone, next) = List(2) { Phone("o$it") }
        friends(sender, receiver)
        val id = send(sender, receiver)
        meet(sender, gone, rounds = 1) { it is BundleFrame }
        meet(sender, next)
        assertTrue(!next.holds(id))
        clock.advance(now.handOnRetryMs + 1)
        meet(sender, next)
        assertTrue(next.holds(id))
        assertEquals(1, sender.handedOn(id))
    }

    @Test
    fun aCopyWhoseThanksGotLostStillCounts() {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        val others = List(5) { Phone("o$it") }
        friends(sender, receiver)
        val id = send(sender, receiver)
        meet(sender, others[0], rounds = 1) { it is BundleAckFrame }
        assertTrue(others[0].holds(id))
        assertEquals(0, sender.handedOn(id))
        others.forEach { meet(sender, it) }
        assertEquals(3, sender.handedOn(id))
        assertEquals(3, others.count { it.holds(id) })
    }

    @Test
    fun aPhoneThatAskedTwiceGetsOneCopy() {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        friends(sender, receiver)
        val id = send(sender, receiver)
        val hash = sender.store.bundlesById(id).single().bundle.ciphertextHash
        val want = com.chmod777.itantra.protocol.WantEntry(id, hash, com.chmod777.itantra.protocol.WantMode.RELAY)
        val asker = SessionBudget("asker")
        assertTrue(sender.node.serveWant(want, asker) != null)
        sender.node.onAck(BundleAckFrame(id, hash, com.chmod777.itantra.protocol.AckStatus.PERSISTED), asker)
        assertNull(sender.node.serveWant(want, asker))
        // The same when it says that it had it already, or when it lists it.
        val quick = SessionBudget("quick")
        assertTrue(sender.node.serveWant(want, quick) != null)
        sender.node.onAck(BundleAckFrame(id, hash, com.chmod777.itantra.protocol.AckStatus.ALREADY_HAVE), quick)
        assertNull(sender.node.serveWant(want, quick))
        val lister = SessionBudget("lister")
        sender.node.planEncounter(sender.node.inventory(), lister)
        assertNull(sender.node.serveWant(want, lister))
        assertEquals("only one was handed on", 1, sender.handedOn(id))
        assertTrue("others still get it", sender.node.serveWant(want, SessionBudget("other")) != null)
    }

    @Test
    fun aCopyThatIsConfirmedLateCountsBesideTheNextOne() = runBlocking<Unit> {
        val sender = Phone("sender")
        val receiver = Phone("receiver")
        friends(sender, receiver)
        val id = send(sender, receiver)
        val stored = sender.store.bundlesById(id).single()
        fun ack() = BundleAckFrame(id, stored.bundle.ciphertextHash, com.chmod777.itantra.protocol.AckStatus.PERSISTED)
        val want = com.chmod777.itantra.protocol.WantEntry(id, stored.bundle.ciphertextHash, com.chmod777.itantra.protocol.WantMode.RELAY)
        val slow = SessionBudget("slow")
        val quick = SessionBudget("quick")
        assertTrue(sender.node.serveWant(want, slow) != null)
        assertNull("one at a time", sender.node.serveWant(want, quick))
        assertNull("it is still on its way", sender.node.serveWant(want, slow))
        clock.advance(now.handOnRetryMs + 1)
        assertTrue(sender.node.serveWant(want, quick) != null)
        sender.node.onAck(ack(), slow)
        sender.node.onAck(ack(), quick)
        assertEquals(2, sender.handedOn(id))
        // Saying it again changes nothing.
        sender.node.onAck(ack(), slow)
        sender.node.onAck(ack(), quick)
        assertEquals(2, sender.handedOn(id))
        assertEquals(listOf(1, 2), sender.events.filterIsInstance<DtnEvent.HandedOn>().map { it.times })
    }

    /** Phones that meet by chance, lose pieces, start again, run low, and have different versions. */
    @Test
    fun whateverHappensNothingGoesRoundForEverArrivesTwiceOrStaysBehind() {
        for (seed in 1..25) {
            val chance = Random(seed)
            val phones = List(12) { Phone("r$it", if (chance.nextInt(4) == 0) before else now) }
            val (writer, reader) = phones
            friends(writer, reader)
            val ids = List(3) { send(writer, reader, "text $it", Priority.entries[it % 2]) }
            repeat(250) {
                val (a, b) = phones.shuffled(chance)
                when (chance.nextInt(12)) {
                    0 -> a.restart()
                    1 -> clock.advance(chance.nextLong(120_000))
                    2 -> a.node.setCarry(Carry.entries[chance.nextInt(3)])
                    3 -> a.node.sweep()
                    else -> { val bad = chance.nextInt(5) == 0; meet(a, b, rounds = 1) { bad && chance.nextInt(3) == 0 } }
                }
            }
            val what = "seed $seed"
            for (phone in phones) {
                assertTrue("$what: ${phone.name} took ${phone.taken} copies", phone.taken <= 2 * ids.size)
                phone.node.storedBundles().filter { phone.config === now }.forEach { assertTrue("$what: handed on ${it.handedOn}", it.handedOn <= now.handOnLimit) }
                phone.node.storedBundles().forEach { assertTrue("$what: ${it.hopCount} hops", it.hopCount <= now.privateHopGuard) }
                phone.node.setCarry(Carry.YES)
            }
            // At last everybody meets everybody without trouble.
            repeat(4) { for (i in phones.indices) for (j in 0 until i) meet(phones[i], phones[j]) }
            assertEquals(what, listOf("text 0", "text 1", "text 2"), reader.texts.sorted())
            ids.forEach { assertEquals(what, DeliveryState.DELIVERED, writer.state(it)) }
            phones.forEach { assertTrue("$what: ${it.name} still carries something", it.node.storedBundles().isEmpty()) }
        }
    }

    /** A phone that was off for days still has the message, and has forgotten nothing but the time. */
    @Test
    fun aMessageFromAPhoneThatWasOffForDaysIsNotShownAgain() {
        val phones = line(3)
        val (writer, middle, reader) = phones
        val late = Phone("late")
        val id = send(writer, reader)
        meet(writer, late)
        phones.stand(passes = 5)
        assertEquals(DeliveryState.DELIVERED, writer.state(id))
        late.node.sweep()
        clock.reboot(offForMs = 3 * now.normalPrivateLifetimeMs)
        phones.forEach { it.node.sweep() }
        late.node.sweep()
        assertTrue(late.holds(id))
        repeat(3) { listOf(middle, writer, reader).forEach { meet(late, it) } }
        assertEquals(listOf("I am safe"), reader.texts)
        clock.advance(now.normalPrivateLifetimeMs)
        (phones + late).forEach { it.node.sweep(); assertTrue(it.name, it.node.storedBundles().isEmpty()) }
    }
}
