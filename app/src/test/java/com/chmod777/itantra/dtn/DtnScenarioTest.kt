package com.chmod777.itantra.dtn

import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.live.LiveSignal
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.AckStatus
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.protocol.BundleAckFrame
import com.chmod777.itantra.protocol.BundleFrame
import com.chmod777.itantra.protocol.InventoryEndFrame
import com.chmod777.itantra.protocol.InventoryFrame
import com.chmod777.itantra.protocol.LiveTag
import com.chmod777.itantra.protocol.Priority
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.TombstoneV1
import com.chmod777.itantra.protocol.WantEntry
import com.chmod777.itantra.protocol.WantFrame
import com.chmod777.itantra.protocol.WantMode
import com.chmod777.itantra.rules.Carry
import com.chmod777.itantra.session.FrameSink
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryDtnStore
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DtnScenarioTest {
    private val config = ProtocolConfig.DEFAULT
    private val clock = FakeClock()

    inner class Peer(val name: String) {
        val identity = LocalIdentity.generate(name)
        val contacts = InMemoryTrustedContactStore()
        var store = InMemoryDtnStore()
        var node = DtnNode(identity, contacts, store, clock, config)
        val delivered = mutableListOf<DeliveredMessage>()
        val sessionKey = "session-of-$name"

        fun trust(other: Peer) {
            val capsule = ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(other.identity.signedCapsule()))
            contacts.upsert(TrustedContact.fromVerifiedCapsule(capsule, other.name, 0))
        }

        fun restartProcess() {
            node = DtnNode(identity, contacts, store, clock, config)
        }

        fun copies(bundleId: ByteArray) = store.bundlesById(bundleId)
        fun tokens(bundleId: ByteArray) = copies(bundleId).sumOf { it.copyTokens }
        fun outgoingState(bundleId: ByteArray) = store.outgoing(bundleId)?.state
    }

    /** One physical encounter: both inventories, all wants, bundles, acks and tombstones, through the real codec. */
    private fun meet(a: Peer, b: Peer, rounds: Int = 2) = runBlocking {
        repeat(rounds) {
            val toA = ArrayDeque<ByteArray>()
            val toB = ArrayDeque<ByteArray>()
            val ea = DtnEncounter(a.node, FrameSink { toB.addLast(it.encode()) }, b.sessionKey, config, clock, MetricsSink.NONE)
            val eb = DtnEncounter(b.node, FrameSink { toA.addLast(it.encode()) }, a.sessionKey, config, clock, MetricsSink.NONE)
            ea.startRound(force = true)
            eb.startRound(force = true)
            var guard = 0
            while ((toA.isNotEmpty() || toB.isNotEmpty()) && guard++ < 10_000) {
                toA.removeFirstOrNull()?.let { ea.handle(ProtocolFrame.decode(it, config)) }
                toB.removeFirstOrNull()?.let { eb.handle(ProtocolFrame.decode(it, config)) }
                while (ea.serveOne() || eb.serveOne()) Unit
            }
            // Collect delivered events emitted during this encounter.
            a.delivered.clear(); a.delivered += a.node.deliveredMessages()
            b.delivered.clear(); b.delivered += b.node.deliveredMessages()
        }
    }

    private fun trustedPair(): Triple<Peer, Peer, Peer> {
        val vivek = Peer("vivek")
        val rahul = Peer("rahul")
        val relay = Peer("relay")
        vivek.trust(rahul)
        rahul.trust(vivek)
        return Triple(vivek, relay, rahul)
    }

    @Test
    fun aPhoneThatStopsCarryingStillGetsAndSendsItsOwn() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "first", "en")
        relay.node.setCarry(Carry.NOTHING_NEW)
        meet(vivek, relay)
        assertTrue("nothing new is taken", relay.node.storedBundles().isEmpty())
        relay.node.setCarry(Carry.YES)
        meet(vivek, relay)
        assertEquals(1, relay.copies(out.bundleId).size)
        relay.node.setCarry(Carry.NOTHING_NEW)
        assertEquals("what it has it still hands over", 1, relay.copies(out.bundleId).size)
        // Out of space: other people's messages go, its own unsent one stays.
        relay.trust(rahul)
        rahul.trust(relay)
        val own = relay.node.createMessage(rahul.identity.nodeId, "mine", "en")
        relay.node.setCarry(Carry.NOTHING)
        assertTrue(relay.copies(out.bundleId).isEmpty())
        assertEquals(1, relay.copies(own.bundleId).size)
        rahul.node.setCarry(Carry.NOTHING)
        meet(relay, rahul)
        assertEquals("its own messages come and go as always", listOf("mine"), rahul.delivered.map { it.text })
    }

    @Test
    fun testA_directTrustedMessageEndsDeliveredOnlyAfterReceipt() {
        val (vivek, _, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "I am safe", "en")
        assertEquals(DeliveryState.QUEUED, vivek.outgoingState(out.bundleId))
        meet(vivek, rahul, rounds = 1)
        assertEquals(listOf("I am safe"), rahul.delivered.map { it.text })
        // Rahul accepted a delivery copy, but no receipt has reached Vivek yet.
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))
        meet(vivek, rahul, rounds = 1)
        assertEquals(DeliveryState.DELIVERED, vivek.outgoingState(out.bundleId))
        assertNotNull(vivek.store.receipt(out.bundleId))
    }

    @Test
    fun readingGoesOnWhileALargeMessageIsBeingSent() = runBlocking<Unit> {
        val (vivek, relay, rahul) = trustedPair()
        vivek.node.createMessage(rahul.identity.nodeId, "for them", "en")
        relay.trust(rahul)
        relay.node.createMessage(rahul.identity.nodeId, "for us", "en")
        val sent = mutableListOf<ProtocolFrame>()
        val radio = kotlinx.coroutines.sync.Mutex()
        val slow = kotlinx.coroutines.CompletableDeferred<Unit>()
        val encounter = DtnEncounter(vivek.node, FrameSink { radio.lock(); if (it is BundleFrame) slow.await(); sent += it; radio.unlock() }, relay.sessionKey, config, clock, MetricsSink.NONE)
        val serving = launch(Dispatchers.Unconfined) { encounter.serve() }
        encounter.handle(WantFrame(1, vivek.node.inventory().map { WantEntry(it.bundleId, it.ciphertextHash, WantMode.RELAY) }))
        assertTrue("the radio is busy", radio.isLocked)
        // One connection reads its frames one after the other, and more than 64 that wait end it.
        val read = kotlinx.coroutines.withTimeoutOrNull(2_000) {
            repeat(65) {
                encounter.handle(InventoryFrame(it.toLong(), 0, relay.node.inventory()))
                encounter.handle(InventoryEndFrame(it.toLong(), 1))
            }
        }
        assertNotNull("reading stood still", read)
        slow.complete(Unit)
        assertTrue("the answers follow", sent.any { it is WantFrame })
        serving.cancel()
    }

    @Test
    fun listsAreCountedWhateverTheirPagesAreCalled() = runBlocking<Unit> {
        val a = Peer("a")
        fun flood(send: suspend (DtnEncounter, Long) -> Boolean) = runBlocking {
            val encounter = DtnEncounter(a.node, FrameSink { }, "peer", config, clock, MetricsSink.NONE)
            (1L..1_000L).firstOrNull { !send(encounter, it) }
        }
        assertNotNull("numbered from 1", flood { e, round -> e.handle(InventoryFrame(round, 1, emptyList())) && e.handle(InventoryEndFrame(round, 1)) })
        assertNotNull("without any page", flood { e, round -> e.handle(InventoryEndFrame(round, 0)) })
        assertNotNull("never finished", flood { e, round -> e.handle(InventoryFrame(round, 1, emptyList())) })
    }

    @Test
    fun aLiveSignalSaysWhereItsPhoneIsInTheAir() = runBlocking<Unit> {
        val (vivek, relay, rahul) = trustedPair()
        val events = mutableListOf<DtnEvent>()
        val watching = launch(Dispatchers.Unconfined) { rahul.node.events.collect { events += it } }
        val id = ByteArray(LiveTag.ID_BYTES) { 7 }
        vivek.node.sendLiveSignal(rahul.identity.nodeId, LiveTag(id, LiveSignal.INVITE, ByteArray(8) { 0x2a }), 60_000)
        assertTrue("the phones in between cannot read it", vivek.node.storedBundles().none { "2a".repeat(8) in it.immutableBytes.toHex() })
        meet(vivek, relay)
        meet(relay, rahul)
        vivek.node.sendLiveSignal(rahul.identity.nodeId, LiveTag(id, LiveSignal.HERE), 60_000)
        meet(vivek, rahul)
        assertEquals(listOf("2a".repeat(8), null), events.filterIsInstance<DtnEvent.LiveSignalled>().map { it.phoneHex })
        watching.cancel()
    }

    @Test
    fun aSentenceKnowsHowLongItWasOnItsWayAlsoThroughAnotherPhone() = runBlocking {
        val (vivek, relay, rahul) = trustedPair()
        val events = mutableListOf<DtnEvent>()
        val watching = launch(Dispatchers.Unconfined) { rahul.node.events.collect { events += it } }
        val say = LiveTag(ByteArray(LiveTag.ID_BYTES) { 7 }, LiveSignal.SAY)
        vivek.node.createMessage(rahul.identity.nodeId, "straight away", "en", live = say)
        meet(vivek, rahul)
        vivek.node.createMessage(rahul.identity.nodeId, "the long way", "en", live = say)
        clock.advance(9_000)
        meet(vivek, relay)
        clock.advance(12_000)
        meet(relay, rahul)
        val said = events.filterIsInstance<DtnEvent.MessageDelivered>()
        assertEquals(listOf("straight away" to 0L, "the long way" to 21_000L), said.map { it.message.text to it.ageMs })
        assertEquals("nothing is lost", 2, rahul.delivered.size)
        watching.cancel()
    }

    @Test
    fun liveSignalsCrossARelayAndLeaveNothingBehind() = runBlocking {
        val (vivek, relay, rahul) = trustedPair()
        val events = mutableListOf<DtnEvent>()
        val watching = launch(Dispatchers.Unconfined) { rahul.node.events.collect { events += it } }
        val id = ByteArray(LiveTag.ID_BYTES) { 7 }
        vivek.node.sendLiveSignal(rahul.identity.nodeId, LiveTag(id, LiveSignal.INVITE), 60_000)
        vivek.node.createMessage(rahul.identity.nodeId, "come down", "en", live = LiveTag(id, LiveSignal.SAY))
        meet(vivek, relay)
        meet(relay, rahul)
        val signal = events.filterIsInstance<DtnEvent.LiveSignalled>().single()
        assertEquals("07".repeat(8), signal.liveIdHex)
        assertEquals(LiveSignal.INVITE, signal.signal)
        assertNull("it came through another phone", signal.directPeer)
        val said = events.filterIsInstance<DtnEvent.MessageDelivered>().single()
        assertEquals("07".repeat(8), said.liveIdHex)
        // Only the words are kept as a message, and only they get a receipt.
        assertEquals(listOf("come down"), rahul.delivered.map { it.text })
        assertEquals(1, rahul.node.storedBundles().size)
        assertEquals(1, vivek.node.outgoingMessages().size)

        vivek.node.sendLiveSignal(rahul.identity.nodeId, LiveTag(id, LiveSignal.LEAVE), 60_000)
        clock.elapsed += 61_000
        meet(vivek, rahul)
        assertEquals("a signal that is too old is not heard", 1, events.filterIsInstance<DtnEvent.LiveSignalled>().size)
        vivek.node.sendLiveSignal(rahul.identity.nodeId, LiveTag(id, LiveSignal.LEAVE), 60_000)
        meet(vivek, rahul)
        assertEquals(vivek.sessionKey, events.filterIsInstance<DtnEvent.LiveSignalled>().last().directPeer)
        watching.cancel()
    }

    @Test
    fun testB_storeCarryForwardThroughRelayThatCannotRead() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "Meet me at the shelter", "hi")
        meet(vivek, relay)
        // Relay accepted a copy: sender is RELAYED, never DELIVERED on a hop ACK.
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))
        assertEquals(2, relay.tokens(out.bundleId))
        assertEquals(2, vivek.tokens(out.bundleId))
        assertTrue(relay.node.deliveredMessages().isEmpty())
        relay.copies(out.bundleId).forEach {
            assertFalse(String(it.immutableBytes, Charsets.ISO_8859_1).contains("shelter"))
        }
        // Vivek and Rahul never meet. Relay later meets Rahul.
        meet(relay, rahul)
        assertEquals(listOf("Meet me at the shelter"), rahul.delivered.map { it.text })
        assertEquals("hi", rahul.delivered.single().language)
        // Rahul's tombstone removed the relay copy; the relay now carries Rahul's receipt.
        assertTrue(relay.copies(out.bundleId).isEmpty())
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))
        // Relay later meets Vivek again with the receipt.
        meet(relay, vivek)
        assertEquals(DeliveryState.DELIVERED, vivek.outgoingState(out.bundleId))
        assertTrue(vivek.copies(out.bundleId).isEmpty())
    }

    @Test
    fun testC_duplicateRoutesDeliverExactlyOnce() {
        val (vivek, r1, rahul) = trustedPair()
        val r2 = Peer("r2")
        val out = vivek.node.createMessage(rahul.identity.nodeId, "once", "en")
        meet(vivek, r1)
        meet(vivek, r2)
        meet(r1, rahul)
        meet(r2, rahul)
        meet(r1, rahul)
        assertEquals(1, rahul.node.deliveredMessages().size)
        assertTrue(r2.copies(out.bundleId).isEmpty())
    }

    @Test
    fun testD_falseDestinationClaimCannotDeleteHonestCopyOrDeliver() {
        val (vivek, _, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "private", "en")
        val stored = vivek.copies(out.bundleId).single()
        val budget = SessionBudget("mallory-session")
        // Mallory claims to be the destination repeatedly.
        var served = 0
        repeat(config.maxDestinationClaimsPerSession + 5) {
            if (vivek.node.serveWant(WantEntry(out.bundleId, stored.bundle.ciphertextHash, WantMode.DESTINATION), budget) != null) served++
        }
        assertEquals(config.maxDestinationClaimsPerSession, served)
        // A rate limit, not a lifetime cap: a legitimate recipient is served again next minute
        // (regression: a long-lived BLE session stalled after 16 messages on real phones).
        clock.advance(61_000)
        assertNotNull(vivek.node.serveWant(WantEntry(out.bundleId, stored.bundle.ciphertextHash, WantMode.DESTINATION), budget))
        // Mallory "acknowledges" as a destination: at most RELAYED, and our copy stays.
        vivek.node.onAck(BundleAckFrame(out.bundleId, stored.bundle.ciphertextHash, AckStatus.ACCEPTED_AS_DESTINATION_ATTEMPT), budget)
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))
        assertEquals(1, vivek.copies(out.bundleId).size)
        // A forged tombstone (random secret) is ignored.
        assertFalse(vivek.node.onTombstone(TombstoneV1(out.bundleId, ByteArray(32) { 7 }, 1000).encode()))
        assertEquals(1, vivek.copies(out.bundleId).size)
    }

    @Test
    fun testE_expiryRemovesBundleAndMarksSenderExpired() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "urgent", "en", Priority.URGENT)
        meet(vivek, relay)
        clock.advance(config.urgentPrivateLifetimeMs + 1)
        vivek.node.sweep()
        relay.node.sweep()
        assertTrue(vivek.copies(out.bundleId).isEmpty())
        assertTrue(relay.copies(out.bundleId).isEmpty())
        assertEquals(DeliveryState.EXPIRED, vivek.outgoingState(out.bundleId))
        // Expired bundles are not re-accepted from the seen record's perspective and not offered.
        assertTrue(relay.node.inventory().isEmpty())
    }

    @Test
    fun testH_processRestartKeepsBundleRoutable() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "survive", "en")
        meet(vivek, relay)
        relay.restartProcess()
        assertEquals(1, relay.copies(out.bundleId).size)
        meet(relay, rahul)
        assertEquals(listOf("survive"), rahul.node.deliveredMessages().map { it.text })
    }

    @Test
    fun rebootResumesAgeFromLastPersistedValue() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "age", "en", Priority.URGENT)
        meet(vivek, relay)
        clock.advance(2 * 60 * 60_000L)
        relay.node.sweep() // persists age = 2 h
        // The phone is off for a long time; elapsedRealtime resets. Age must not go negative or reset to 0.
        clock.reboot(offForMs = 10 * 60 * 60_000L)
        val age = relay.copies(out.bundleId).single().age.effectiveAgeMs(clock)
        assertTrue("age $age", age >= 2 * 60 * 60_000L)
        // The service sweeps on start, re-basing ages onto the new boot so they keep counting.
        relay.node.sweep()
        clock.advance(config.urgentPrivateLifetimeMs - 2 * 60 * 60_000L)
        relay.node.sweep()
        assertTrue(relay.copies(out.bundleId).isEmpty())
    }

    /** Since 1.5 the budget of 4 copies no longer ends a chain: every phone may hand a message to 3 others, and never to more. */
    @Test
    fun handingOnNeverExceedsThreePerPhoneAcrossRepeatedEncounters() {
        val (sender, _, receiver) = trustedPair()
        val relays = List(6) { Peer("r$it") }
        val out = sender.node.createMessage(receiver.identity.nodeId, "spray", "en")
        // The sender meets everyone, repeatedly; relays also meet each other.
        repeat(2) { relays.forEach { meet(sender, it) } }
        assertEquals("the sender stops after three", config.handOnLimit, relays.count { it.copies(out.bundleId).isNotEmpty() })
        for (i in relays.indices) for (j in relays.indices) if (i < j) meet(relays[i], relays[j])
        repeat(2) { relays.forEach { meet(sender, it) } }
        val all = relays + sender
        assertTrue("everybody has one copy", all.all { it.copies(out.bundleId).size == 1 })
        assertTrue(all.all { it.copies(out.bundleId).single().handedOn <= config.handOnLimit })
        assertEquals("each copy was handed on once", relays.size, all.sumOf { it.copies(out.bundleId).single().handedOn })
    }

    @Test
    fun lostAckIsReconciledOnTheNextEncounterWithTheSamePeer() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "ack lost", "en")
        val stored = vivek.copies(out.bundleId).single()
        val vivekBudgetForRelay = SessionBudget(relay.sessionKey)
        val frame = vivek.node.serveWant(WantEntry(out.bundleId, stored.bundle.ciphertextHash, WantMode.RELAY), vivekBudgetForRelay)!!
        // The relay persists, but its ACK never reaches Vivek.
        val relayBudget = SessionBudget(vivek.sessionKey).apply { outstandingWants[stored.storageKey] = WantMode.RELAY }
        assertEquals(AckStatus.PERSISTED, relay.node.ingest(frame, relayBudget).ack.status)
        assertEquals(4, vivek.tokens(out.bundleId))
        assertEquals(2, vivek.node.inventory().single().copyTokens) // 2 of 4 are promised, not offered twice
        // Next encounter with the same peer session shows the relay holding it: the split commits.
        meet(vivek, relay, rounds = 1)
        assertEquals(2, vivek.tokens(out.bundleId))
        assertNull(vivek.copies(out.bundleId).single().pendingSplit)
    }

    @Test
    fun unsolicitedAndTamperedBundlesAreRejected() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "x", "en")
        val stored = vivek.copies(out.bundleId).single()
        val frame = vivek.node.serveWant(WantEntry(out.bundleId, stored.bundle.ciphertextHash, WantMode.RELAY), SessionBudget("k"))!!
        // Relay never asked for it.
        assertEquals(AckStatus.REJECTED, relay.node.ingest(frame, SessionBudget(vivek.sessionKey)).ack.status)
        // Destination copy whose ciphertext was altered: Rahul refuses and records nothing as seen.
        val tampered = frame.immutableBytes.copyOf().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        val rahulBudget = SessionBudget(vivek.sessionKey).apply { outstandingWants[stored.storageKey] = WantMode.DESTINATION }
        val result = rahul.node.ingest(com.chmod777.itantra.protocol.BundleFrame(WantMode.DESTINATION, tampered, frame.relayState), rahulBudget)
        assertEquals(AckStatus.REJECTED, result.ack.status)
        assertNull(rahul.store.seen(stored.storageKey))
        assertTrue(rahul.node.deliveredMessages().isEmpty())
        // The genuine bundle is still accepted afterwards (audit #4).
        meet(vivek, rahul, rounds = 1)
        assertEquals(1, rahul.node.deliveredMessages().size)
    }

    @Test
    fun replayedTombstoneIsIdempotentAndRequiresEvidence() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "t", "en")
        val tomb = TombstoneV1(out.bundleId, out.deletionSecret, 1_000).encode()
        // A stranger with no evidence stores nothing.
        assertFalse(relay.node.onTombstone(tomb))
        assertNull(relay.store.tombstone(out.bundleId))
        meet(vivek, relay)
        assertTrue(relay.node.onTombstone(tomb))
        assertTrue(relay.node.onTombstone(tomb))
        assertTrue(relay.copies(out.bundleId).isEmpty())
        // A tombstoned bundle is not re-accepted.
        meet(vivek, relay)
        assertTrue(relay.copies(out.bundleId).isEmpty())
    }

    @Test
    fun inventoryListsUrgentThenOldestFirst() {
        val (vivek, _, rahul) = trustedPair()
        val first = vivek.node.createMessage(rahul.identity.nodeId, "first", "en")
        clock.advance(1_000)
        val second = vivek.node.createMessage(rahul.identity.nodeId, "second", "en")
        clock.advance(1_000)
        val urgent = vivek.node.createMessage(rahul.identity.nodeId, "urgent", "en", Priority.URGENT)
        val order = vivek.node.inventory().map { it.bundleId.toList() }
        assertEquals(listOf(urgent.bundleId, first.bundleId, second.bundleId).map { it.toList() }, order)
    }

    @Test
    fun untrustedRecipientIsRefused() {
        val vivek = Peer("vivek")
        val stranger = Peer("stranger")
        val result = runCatching { vivek.node.createMessage(stranger.identity.nodeId, "hi", "en") }
        assertTrue(result.exceptionOrNull()?.message == "Cannot securely identify this recipient.")
    }

    // E1 (test day 2026-10-23, bundle a10b5860): a bundle stored as a relay copy while its sender was
    // not trusted was never delivered after trust came back; the sender stayed "Relayed".

    @Test
    fun e1_messageHeldAsRelayCopyIsDeliveredOnceTheSenderIsTrusted() {
        // T4B1 order: trusted both ways and linked, Rahul removes Vivek, Vivek sends, Rahul re-adds Vivek.
        val (vivek, _, rahul) = trustedPair()
        meet(vivek, rahul)
        rahul.contacts.remove(vivek.identity.nodeId)
        val out = vivek.node.createMessage(rahul.identity.nodeId, "T4B1 receiver removes sender", "en")
        meet(vivek, rahul)
        assertTrue(rahul.node.deliveredMessages().isEmpty())
        assertEquals(BundleOrigin.RELAY, rahul.copies(out.bundleId).single().origin)
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))

        rahul.trust(vivek)
        meet(vivek, rahul)
        assertEquals(listOf("T4B1 receiver removes sender"), rahul.node.deliveredMessages().map { it.text })
        assertTrue(rahul.copies(out.bundleId).isEmpty())
        assertEquals(DeliveryState.DELIVERED, vivek.outgoingState(out.bundleId))
        assertTrue(vivek.copies(out.bundleId).isEmpty())
        // Shown and spoken once only.
        meet(vivek, rahul)
        assertEquals(1, rahul.node.deliveredMessages().size)
    }

    @Test
    fun e1_receiptHeldAsRelayCopyMarksDeliveredOnceTheRecipientIsTrusted() {
        // T4B2: the sender removed the recipient after sending, so the recipient's receipt was held as a relay copy.
        val (vivek, _, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "T4B2 sender removes receiver", "en")
        vivek.contacts.remove(rahul.identity.nodeId)
        meet(vivek, rahul)
        assertEquals(1, rahul.node.deliveredMessages().size)
        assertTrue(vivek.store.allBundles().any { it.origin == BundleOrigin.RELAY })
        assertEquals(DeliveryState.RELAYED, vivek.outgoingState(out.bundleId))

        vivek.trust(rahul)
        meet(vivek, rahul)
        assertEquals(DeliveryState.DELIVERED, vivek.outgoingState(out.bundleId))
        assertNotNull(vivek.store.receipt(out.bundleId))
        assertTrue(vivek.store.allBundles().none { it.origin == BundleOrigin.RELAY })
    }

    @Test
    fun e1_trustingTheSenderOfARelayCopyAddressedToSomeoneElseDeliversNothing() {
        val (vivek, relay, rahul) = trustedPair()
        val out = vivek.node.createMessage(rahul.identity.nodeId, "for rahul only", "en")
        meet(vivek, relay)
        relay.trust(vivek)
        meet(vivek, relay)
        assertTrue(relay.node.deliveredMessages().isEmpty())
        assertEquals(BundleOrigin.RELAY, relay.copies(out.bundleId).single().origin)
    }

    @Test
    fun e1_tamperedRelayCopyIsNotDeliveredAfterTrust() {
        val vivek = Peer("vivek")
        val rahul = Peer("rahul")
        vivek.trust(rahul)
        val out = vivek.node.createMessage(rahul.identity.nodeId, "genuine", "en")
        val original = vivek.copies(out.bundleId).single()
        val b = original.bundle
        val flipped = b.ciphertext.copyOf().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        val forged = com.chmod777.itantra.protocol.PrivateBundleV1(
            b.bundleId, b.destinationTag, b.lifetimeMs, b.priority, b.deletionCommitment, b.ciphertextHash, flipped, b.kind,
        )
        rahul.store.putBundle(original.copy(bundle = forged, origin = BundleOrigin.RELAY, sourcePeerSessionKey = "mallory"))

        rahul.trust(vivek)
        rahul.node.planEncounter(emptyList(), SessionBudget("anyone"))
        assertTrue(rahul.node.deliveredMessages().isEmpty())
        assertNull(rahul.store.tombstone(out.bundleId))
    }
}
