package com.chmod777.itantra.dtn

import com.chmod777.itantra.crypto.OpenFailure
import com.chmod777.itantra.crypto.OpenedPayload
import com.chmod777.itantra.crypto.PrivateMessageCrypto
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.identity.TrustedContactStore
import com.chmod777.itantra.live.LiveSignal
import com.chmod777.itantra.protocol.AckStatus
import com.chmod777.itantra.protocol.BundleAckFrame
import com.chmod777.itantra.protocol.BundleFrame
import com.chmod777.itantra.protocol.BundleSummary
import com.chmod777.itantra.protocol.LiveTag
import com.chmod777.itantra.protocol.Priority
import com.chmod777.itantra.protocol.PrivateBundleV1
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.RelayState
import com.chmod777.itantra.protocol.TombstoneV1
import com.chmod777.itantra.protocol.WantEntry
import com.chmod777.itantra.protocol.WantMode
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.rules.Carry
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Observable DTN events for the product UI, TTS boundary and metrics. Never carries relay plaintext. */
sealed interface DtnEvent {
    /** This phone is the authenticated end recipient. The only path that may trigger TTS. */
    /** [ageMs] is how long the message has been on its way. Every phone adds its own share, so clocks that disagree do not matter. */
    data class MessageDelivered(val message: DeliveredMessage, val from: TrustedContact, val liveIdHex: String? = null, val directPeer: String? = null, val ageMs: Long = 0) : DtnEvent
    /** Joining, leaving, or "still here". [directPeer] is the connection it came over, when it came from the writer's own phone. */
    data class LiveSignalled(val from: TrustedContact, val liveIdHex: String, val signal: LiveSignal, val directPeer: String?, val phoneHex: String? = null) : DtnEvent
    /** The phone at the other end of [sessionKey] took a message as the one it was meant for. A hint only: its word is not proof. */
    data class HandedOver(val recipientNodeIdHex: String, val sessionKey: String) : DtnEvent
    data class OutgoingStateChanged(val message: OutgoingMessage) : DtnEvent
    data class BundleStored(val bundleKeyShort: String, val origin: BundleOrigin, val tokens: Int, val hopCount: Int) : DtnEvent
    data class BundleRemoved(val bundleKeyShort: String, val reason: String) : DtnEvent
    data class Rejected(val reason: String) : DtnEvent
    /** Something for this phone's owner arrived, [through] so many other phones; 0 is straight from the writer. */
    data class Arrived(val receipt: Boolean, val through: Int) : DtnEvent
    /** A message went on to one more phone that is not its receiver, now [times] in all. */
    data class HandedOn(val times: Int) : DtnEvent
    data object StoreChanged : DtnEvent
}

/**
 * Per-session abuse budget (spec §52). One instance per Noise session; a new
 * session identity starts fresh but is still bounded.
 */
class SessionBudget(val peerSessionKey: String, private val windowMs: Long = 60_000) {
    private val claimTimes = ArrayDeque<Long>()
    private val accepted = ArrayDeque<Pair<Long, Int>>()
    val outstandingWants = HashMap<String, WantMode>()
    /** Copies sent to this phone over this connection that it has neither confirmed nor refused yet. */
    val unconfirmed = HashSet<String>()
    /** What this phone said it has. It may have asked before it got it from somebody else, or asked twice. */
    private val has = HashSet<String>()

    fun nowHas(storageKey: String, atMost: Int) {
        if (has.size >= atMost) has.clear() // Only a saving: at worst something is sent once more, and refused.
        has += storageKey
    }

    fun alreadyHas(storageKey: String) = storageKey in has

    /**
     * Rate limits over a sliding window, not lifetime caps: a BLE session can last hours,
     * and a lifetime cap starved a legitimate recipient after 16 messages (two-phone test).
     */
    fun tryDestinationClaim(nowMs: Long, maxPerWindow: Int): Boolean {
        while (claimTimes.isNotEmpty() && nowMs - claimTimes.first() >= windowMs) claimTimes.removeFirst()
        if (claimTimes.size >= maxPerWindow) return false
        claimTimes.addLast(nowMs)
        return true
    }

    fun tryAccept(nowMs: Long, bytes: Int, maxBundlesPerWindow: Int, maxBytesPerWindow: Long): Boolean {
        while (accepted.isNotEmpty() && nowMs - accepted.first().first >= windowMs) accepted.removeFirst()
        if (accepted.size >= maxBundlesPerWindow || accepted.sumOf { it.second.toLong() } + bytes > maxBytesPerWindow) return false
        accepted.addLast(nowMs to bytes)
        return true
    }
}

/** Result of processing one inbound bundle: the hop ACK plus any tombstones to push back. */
class IngestResult(val ack: BundleAckFrame, val tombstones: List<TombstoneV1>)

/**
 * The store-carry-forward node (spec §20–§31, §48). Pure Kotlin: storage,
 * crypto and time are injected, and all state changes are serialised on [lock].
 */
class DtnNode(
    private val identity: LocalIdentity,
    private val contacts: TrustedContactStore,
    private val store: DtnStore,
    private val clock: DtnClock,
    private val config: ProtocolConfig = ProtocolConfig.DEFAULT,
    private val crypto: PrivateMessageCrypto = PrivateMessageCrypto(config),
) {
    private val lock = Any()
    private val router = SprayRouter(config)
    private val mutableEvents = MutableSharedFlow<DtnEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<DtnEvent> = mutableEvents

    @Volatile private var carry = Carry.YES

    /** Own messages, in either direction, are never affected. */
    fun setCarry(next: Carry) {
        if (next == carry) return
        carry = next
        if (next != Carry.NOTHING) return
        synchronized(lock) {
            store.transaction {
                store.allBundles().filter { it.origin == BundleOrigin.RELAY }.forEach {
                    store.deleteBundle(it.storageKey)
                    emit(DtnEvent.BundleRemoved(it.storageKey.take(8), "low on space"))
                }
            }
        }
        emit(DtnEvent.StoreChanged)
    }

    val localNodeId: ByteArray get() = identity.nodeId

    private fun emit(event: DtnEvent) {
        mutableEvents.tryEmit(event)
    }

    // ------------------------------------------------------------------ origin

    /**
     * Outgoing trusted-message pipeline (spec §50): resolve contact by node_id →
     * sign → seal → tag → bundle → persist BEFORE any transmission.
     */
    fun createMessage(recipientNodeId: ByteArray, text: String, language: String, priority: Priority = Priority.NORMAL, live: LiveTag? = null): OutgoingMessage {
        val recipient = contacts.byNodeId(recipientNodeId)
            ?: throw IllegalArgumentException("Cannot securely identify this recipient.")
        val created = crypto.createMessage(identity, recipient, text, language, priority, clock.wallMs(), live)
        val now = clock.wallMs()
        val outgoing = OutgoingMessage(
            bundleId = created.bundle.bundleId,
            innerMessageId = created.innerMessageId!!,
            recipientNodeId = recipient.nodeId,
            text = text,
            language = language,
            deletionSecret = created.deletionSecret,
            createdWallMs = now,
            state = DeliveryState.QUEUED,
            updatedWallMs = now,
        )
        synchronized(lock) {
            store.transaction {
                store.putBundle(newLocalBundle(created.bundle, priority))
                store.putOutgoing(outgoing)
                markSeen(created.bundle)
            }
        }
        emit(DtnEvent.OutgoingStateChanged(outgoing))
        emit(DtnEvent.StoreChanged)
        return outgoing
    }

    /** Sent and forgotten: no receipt, not in any list, and gone from every phone after [lifetimeMs]. */
    fun sendLiveSignal(recipientNodeId: ByteArray, live: LiveTag, lifetimeMs: Long) {
        require(live.signal != LiveSignal.SAY)
        val recipient = contacts.byNodeId(recipientNodeId) ?: return
        val created = crypto.createMessage(identity, recipient, "", "und", Priority.NORMAL, clock.wallMs(), live, lifetimeMs)
        synchronized(lock) {
            store.transaction {
                store.putBundle(newLocalBundle(created.bundle, Priority.NORMAL))
                markSeen(created.bundle)
            }
        }
        emit(DtnEvent.StoreChanged)
    }

    private fun newLocalBundle(bundle: PrivateBundleV1, priority: Priority) = StoredBundle(
        bundle = bundle,
        immutableBytes = bundle.encodeImmutable(),
        copyTokens = router.initialTokens(priority),
        hopCount = 0,
        age = AgeState.startingAt(0, clock),
        origin = BundleOrigin.LOCAL,
        sourcePeerSessionKey = null,
        createdWallMs = clock.wallMs(),
    )

    private fun markSeen(bundle: PrivateBundleV1) {
        val retainUntil = clock.wallMs() + bundle.lifetimeMs + config.seenGraceMs
        store.putSeen(SeenRecord(bundle.bundleId, bundle.ciphertextHash, bundle.deletionCommitment, retainUntil))
    }

    // --------------------------------------------------------------- inventory

    /** Bounded, non-expired, plaintext-free inventory (spec §24). */
    fun inventory(): List<BundleSummary> = synchronized(lock) {
        val ample = spaceIsAmple()
        store.allBundles()
            .filter { !it.isExpired(clock) && store.tombstone(it.bundle.bundleId) == null }
            // Urgent first, then oldest first. Newest-first starved older messages for minutes
            // once destination claims hit their rate limit (two-phone test).
            .sortedWith(compareByDescending<StoredBundle> { it.bundle.priority.wire }.thenBy { it.remainingLifetimeMs(clock) })
            .take(config.inventoryPageSize * config.maxInventoryPages)
            .map {
                BundleSummary(
                    bundleId = it.bundle.bundleId,
                    ciphertextHash = it.bundle.ciphertextHash,
                    destinationTag = it.bundle.destinationTag,
                    kind = it.bundle.kind,
                    priority = it.bundle.priority,
                    remainingLifetimeMs = it.remainingLifetimeMs(clock),
                    payloadSize = it.bundle.ciphertext.size,
                    copyTokens = router.tokensToOffer(withoutStalledSplit(it), roomy = ample && carriesFreely(it)),
                )
            }
    }

    /** Handing on freely is for the time when there is plenty of room. */
    private fun spaceIsAmple(): Boolean =
        store.bundleCount() < config.maxStoredBundles * config.handOnWhileUsedBelow &&
            store.totalBundleBytes() < config.maxStoredBytes * config.handOnWhileUsedBelow

    /** With a low battery other people's messages keep to the copy budget. This phone's own go on. */
    private fun carriesFreely(stored: StoredBundle) = carry == Carry.YES || stored.origin == BundleOrigin.LOCAL

    /** A transfer that never came to an end holds up the others only for a moment. */
    private fun withoutStalledSplit(stored: StoredBundle): StoredBundle {
        val pending = stored.pendingSplit ?: return stored
        val stalled = pending.bootCount != clock.bootCount() || clock.elapsedMs() - pending.startedElapsedMs > config.handOnRetryMs
        return if (stalled) stored.copy(pendingSplit = null) else stored
    }

    /** The phone behind [budget] has the copy it was sent, or did not take it. */
    private fun settleSplit(stored: StoredBundle, budget: SessionBudget, kept: Boolean) {
        val sentHere = budget.unconfirmed.remove(stored.storageKey)
        val settled = when {
            stored.pendingSplit?.peerSessionKey == budget.peerSessionKey ->
                if (kept) router.afterHandingOn(stored) else stored.copy(pendingSplit = null)
            // It took so long that another phone was promised a copy meanwhile. Both count.
            sentHere && kept -> stored.copy(handedOn = stored.handedOn + 1)
            else -> return
        }
        store.putBundle(settled)
        if (kept) emit(DtnEvent.HandedOn(settled.handedOn))
    }

    /** What to push and pull after receiving a peer's complete inventory. */
    class EncounterPlan(val wants: List<WantEntry>, val tombstones: List<TombstoneV1>)

    fun planEncounter(peerSummaries: List<BundleSummary>, budget: SessionBudget): EncounterPlan = synchronized(lock) {
        val wants = ArrayList<WantEntry>()
        val tombstones = ArrayList<TombstoneV1>()
        val contactList = contacts.all()
        deliverHeldCopiesForNewContacts(contactList)
        for (summary in peerSummaries) {
            val storageKey = key(summary.bundleId, summary.ciphertextHash)
            budget.nowHas(storageKey, atMost = 2 * config.maxStoredBundles)
            // Reconcile an unacknowledged split: this same session peer now evidently holds the bundle (audit A).
            store.bundle(storageKey)?.let { settleSplit(it, budget, kept = true) }
            val tombstone = store.tombstone(summary.bundleId)
            if (tombstone != null) {
                tombstones += TombstoneV1(tombstone.bundleId, tombstone.deletionSecret, remainingTombstoneMs(tombstone))
                continue
            }
            if (store.bundle(storageKey) != null || store.seen(storageKey) != null) continue
            if (wants.size >= config.maxWantsPerEncounterRound) continue
            val isForMe = crypto.matchDestinationTag(identity, contactList, summary.bundleId, summary.destinationTag) != null
            val mode = when {
                isForMe -> WantMode.DESTINATION
                carry == Carry.YES && router.shouldRequestRelay(summary) && hasRoomFor(summary.payloadSize.toLong(), budget.peerSessionKey) -> WantMode.RELAY
                else -> null
            } ?: continue
            wants += WantEntry(summary.bundleId, summary.ciphertextHash, mode)
            budget.outstandingWants[storageKey] = mode
        }
        EncounterPlan(wants, tombstones.take(config.maxWantsPerEncounterRound))
    }

    /** Contacts (node id + keys) the held relay copies were last checked against; empty after a process start. */
    private var checkedContactKeys: Set<String> = emptySet()

    /**
     * E1: a bundle that arrived while its sender was not trusted is held as a relay copy, and the seen
     * check in [planEncounter] never asks for it again. When a contact is new since the last check
     * (first trust, re-added after removal, or after a restart), re-check our relay copies against it.
     * A match goes through [ingestAsDestination], the same tag/open/signature checks as a live delivery.
     */
    private fun deliverHeldCopiesForNewContacts(contactList: List<TrustedContact>) {
        val current = contactList.associateBy { (it.nodeId + it.signingPublicKey + it.encryptionPublicKey).toHex() }
        val added = current.filterKeys { it !in checkedContactKeys }.values.toList()
        checkedContactKeys = current.keys
        if (added.isEmpty()) return
        for (stored in store.allBundles()) {
            if (stored.origin != BundleOrigin.RELAY || stored.isExpired(clock) || store.tombstone(stored.bundle.bundleId) != null) continue
            if (crypto.matchDestination(identity, added, stored.bundle) == null) continue
            ingestAsDestination(stored.bundle, directPeer = null, ageMs = stored.age.effectiveAgeMs(clock), through = stored.hopCount - 1) { status, tombstones ->
                IngestResult(BundleAckFrame(stored.bundle.bundleId, stored.bundle.ciphertextHash, status), tombstones)
            }
        }
    }

    /** This phone remembers it a little longer than a message lives, and other phones refuse a longer time than that. */
    private fun remainingTombstoneMs(record: TombstoneRecord) = (record.expiresAtWallMs - clock.wallMs()).coerceIn(0, config.normalPrivateLifetimeMs)

    // ----------------------------------------------------------------- serving

    /**
     * Serves one WANT (spec §23, §25). A destination claim gets a delivery copy but
     * never deletes our copy; a relay request gets what [SprayRouter] allows, recorded as
     * a pending split until the hop ACK arrives.
     */
    fun serveWant(want: WantEntry, budget: SessionBudget): BundleFrame? = synchronized(lock) {
        val storageKey = key(want.bundleId, want.ciphertextHash)
        val stored = store.bundle(storageKey) ?: return null
        if (stored.isExpired(clock) || store.tombstone(want.bundleId) != null) return null
        val ageMs = stored.age.effectiveAgeMs(clock)
        when (want.mode) {
            WantMode.DESTINATION -> {
                if (!budget.tryDestinationClaim(clock.elapsedMs(), config.maxDestinationClaimsPerSession)) {
                    emit(DtnEvent.Rejected("destination-claim rate limit"))
                    return null
                }
                BundleFrame(WantMode.DESTINATION, stored.immutableBytes, RelayState(0, stored.hopCount, ageMs))
            }
            WantMode.RELAY -> {
                if (budget.alreadyHas(storageKey)) return null
                // Asked again by the same phone over a new connection: the last transfer to it broke off.
                val brokeOff = stored.pendingSplit?.peerSessionKey == budget.peerSessionKey && storageKey !in budget.unconfirmed
                val free = if (brokeOff) stored.copy(pendingSplit = null) else withoutStalledSplit(stored)
                val give = router.tokensToGive(free, roomy = spaceIsAmple() && carriesFreely(stored))
                if (give < 1) return null
                try {
                    store.putBundle(free.copy(pendingSplit = PendingSplit(give, budget.peerSessionKey, clock.elapsedMs(), clock.bootCount())))
                } catch (_: RuntimeException) {
                    // A phone with no space at all. The message stays here, and the connection goes on: it may carry an SOS.
                    return null
                }
                budget.unconfirmed += storageKey
                BundleFrame(WantMode.RELAY, stored.immutableBytes, RelayState(give, stored.hopCount, ageMs))
            }
        }
    }

    // ------------------------------------------------------------------ ingest

    fun ingest(frame: BundleFrame, budget: SessionBudget): IngestResult = synchronized(lock) {
        val bundle = try {
            PrivateBundleV1.decodeImmutable(frame.immutableBytes, config)
        } catch (e: MalformedInputException) {
            emit(DtnEvent.Rejected("malformed bundle: ${e.message}"))
            return IngestResult(BundleAckFrame(ByteArray(16), ByteArray(32), AckStatus.REJECTED), emptyList())
        }
        val storageKey = key(bundle.bundleId, bundle.ciphertextHash)
        fun ack(status: AckStatus, tombstones: List<TombstoneV1> = emptyList()) =
            IngestResult(BundleAckFrame(bundle.bundleId, bundle.ciphertextHash, status), tombstones)

        // Only bundles this node explicitly asked this peer for are accepted.
        if (budget.outstandingWants.remove(storageKey) != frame.mode) {
            emit(DtnEvent.Rejected("unsolicited bundle"))
            return ack(AckStatus.REJECTED)
        }
        store.tombstone(bundle.bundleId)?.let { record ->
            return ack(AckStatus.TOMBSTONED, listOf(TombstoneV1(record.bundleId, record.deletionSecret, remainingTombstoneMs(record))))
        }
        if (frame.relayState.accumulatedAgeMs >= bundle.lifetimeMs) return ack(AckStatus.REJECTED)
        if (!budget.tryAccept(clock.elapsedMs(), frame.immutableBytes.size, config.maxBundlesAcceptedPerSession, config.maxBytesAcceptedPerSession)) {
            emit(DtnEvent.Rejected("per-session acceptance cap"))
            return ack(AckStatus.REJECTED)
        }

        return when (frame.mode) {
            WantMode.DESTINATION -> ingestAsDestination(bundle, budget.peerSessionKey.takeIf { frame.relayState.hopCount == 0 }, frame.relayState.accumulatedAgeMs, frame.relayState.hopCount, ::ack)
            WantMode.RELAY -> ingestAsRelay(bundle, frame, budget, storageKey, ::ack)
        }
    }

    private fun ingestAsRelay(
        bundle: PrivateBundleV1,
        frame: BundleFrame,
        budget: SessionBudget,
        storageKey: String,
        ack: (AckStatus, List<TombstoneV1>) -> IngestResult,
    ): IngestResult {
        if (store.bundle(storageKey) != null || store.seen(storageKey) != null) return ack(AckStatus.ALREADY_HAVE, emptyList())
        val newHopCount = frame.relayState.hopCount + 1
        if (frame.relayState.copyTokens < 1 || newHopCount > config.privateHopGuard) return ack(AckStatus.REJECTED, emptyList())
        if (!makeRoomFor(frame.immutableBytes.size.toLong(), budget.peerSessionKey)) {
            emit(DtnEvent.Rejected("storage full"))
            return ack(AckStatus.REJECTED, emptyList())
        }
        val stored = StoredBundle(
            bundle = bundle,
            immutableBytes = frame.immutableBytes,
            copyTokens = frame.relayState.copyTokens,
            hopCount = newHopCount,
            age = AgeState.startingAt(frame.relayState.accumulatedAgeMs, clock),
            origin = BundleOrigin.RELAY,
            sourcePeerSessionKey = budget.peerSessionKey,
            createdWallMs = clock.wallMs(),
        )
        // Persist before acknowledging: the ACK means "I persisted these bytes" (spec §20).
        store.transaction {
            store.putBundle(stored)
            markSeen(bundle)
        }
        emit(DtnEvent.BundleStored(stored.storageKey.take(8), BundleOrigin.RELAY, stored.copyTokens, stored.hopCount))
        emit(DtnEvent.StoreChanged)
        return ack(AckStatus.PERSISTED, emptyList())
    }

    /**
     * Recipient processing (spec §26 + audit #1/#3/#4). Seen/delivered state is
     * written only after every cryptographic and identity check succeeds.
     */
    private fun ingestAsDestination(bundle: PrivateBundleV1, directPeer: String?, ageMs: Long, through: Int, ack: (AckStatus, List<TombstoneV1>) -> IngestResult): IngestResult {
        val sender = crypto.matchDestination(identity, contacts.all(), bundle) ?: run {
            emit(DtnEvent.Rejected("destination tag does not match any trusted contact"))
            return ack(AckStatus.REJECTED, emptyList())
        }
        val opened = try {
            crypto.open(identity, sender, bundle)
        } catch (e: OpenFailure) {
            emit(DtnEvent.Rejected("destination open failed: ${e.reason}"))
            return ack(AckStatus.REJECTED, emptyList())
        }
        val tombstone = TombstoneV1(bundle.bundleId, opened.deletionSecret, bundle.lifetimeMs)
        if ((opened as? OpenedPayload.Message)?.message?.live?.signal.let { it == null || it == LiveSignal.SAY }) {
            emit(DtnEvent.Arrived(receipt = opened is OpenedPayload.Receipt, through = through))
        }
        store.transaction {
            store.putTombstone(TombstoneRecord(bundle.bundleId, opened.deletionSecret, clock.wallMs() + bundle.lifetimeMs))
            markSeen(bundle)
            // Any relay copy we may hold is now obsolete.
            store.bundlesById(bundle.bundleId).forEach { store.deleteBundle(it.storageKey) }
            when (opened) {
                is OpenedPayload.Message -> {
                    val live = opened.message.live
                    if (live == null || live.signal == LiveSignal.SAY) acceptMessage(opened, bundle, directPeer, ageMs)
                    else emit(DtnEvent.LiveSignalled(opened.from, live.id.toHex(), live.signal, directPeer, live.phone?.toHex()))
                }
                is OpenedPayload.Receipt -> acceptReceipt(opened)
            }
        }
        emit(DtnEvent.StoreChanged)
        return ack(AckStatus.ACCEPTED_AS_DESTINATION_ATTEMPT, listOf(tombstone))
    }

    private fun acceptMessage(opened: OpenedPayload.Message, bundle: PrivateBundleV1, directPeer: String?, ageMs: Long) {
        val message = opened.message
        if (store.delivered(message.innerMessageId) != null) return // Show / speak once (spec §26 step 6–8).
        val delivered = DeliveredMessage(
            innerMessageId = message.innerMessageId,
            bundleId = bundle.bundleId,
            senderNodeId = message.senderNodeId,
            language = message.language,
            text = message.text,
            createdTimeHintMs = message.createdTimeHintMs,
            receivedWallMs = clock.wallMs(),
        )
        store.putDelivered(delivered)
        // Signed end-to-end receipt, routed back as its own private bundle. Receipts never get receipts.
        val receipt = crypto.createReceipt(identity, opened.from, message, clock.wallMs())
        store.putBundle(newLocalBundle(receipt.bundle, receipt.bundle.priority))
        markSeen(receipt.bundle)
        emit(DtnEvent.MessageDelivered(delivered, opened.from, message.live?.id?.toHex(), directPeer, ageMs))
    }

    private fun acceptReceipt(opened: OpenedPayload.Receipt) {
        val receipt = opened.receipt
        val outgoing = store.outgoing(receipt.ackOfBundleId) ?: return
        // The receipt must come from the contact we addressed, for the exact inner message.
        if (!outgoing.recipientNodeId.contentEquals(opened.from.nodeId) ||
            !outgoing.innerMessageId.contentEquals(receipt.ackOfInnerMessageId)
        ) {
            emit(DtnEvent.Rejected("receipt does not match the outgoing message"))
            return
        }
        store.putReceipt(ReceiptRecord(receipt.ackOfBundleId, receipt.recipientNodeId, receipt.receiptTimeHintMs, clock.wallMs()))
        // We know our own deletion secret: stop carrying the original and tombstone it.
        store.bundlesById(outgoing.bundleId).forEach { store.deleteBundle(it.storageKey) }
        store.putTombstone(TombstoneRecord(outgoing.bundleId, outgoing.deletionSecret, clock.wallMs() + config.normalPrivateLifetimeMs))
        if (outgoing.state != DeliveryState.DELIVERED) {
            val updated = outgoing.copy(state = DeliveryState.DELIVERED, updatedWallMs = clock.wallMs())
            store.putOutgoing(updated)
            emit(DtnEvent.OutgoingStateChanged(updated))
        }
    }

    // -------------------------------------------------------------------- acks

    /** Hop ACK handling. Only moves QUEUED → RELAYED; DELIVERED needs a verified receipt. */
    fun onAck(ack: BundleAckFrame, budget: SessionBudget) = synchronized(lock) {
        val storageKey = key(ack.bundleId, ack.ciphertextHash)
        if (ack.status == AckStatus.PERSISTED || ack.status == AckStatus.ALREADY_HAVE) budget.nowHas(storageKey, atMost = 2 * config.maxStoredBundles)
        val stored = store.bundle(storageKey)
        if (stored != null) settleSplit(stored, budget, kept = ack.status == AckStatus.PERSISTED)
        if (ack.status == AckStatus.PERSISTED || ack.status == AckStatus.ACCEPTED_AS_DESTINATION_ATTEMPT) {
            store.outgoing(ack.bundleId)?.let { outgoing ->
                if (ack.status == AckStatus.ACCEPTED_AS_DESTINATION_ATTEMPT) emit(DtnEvent.HandedOver(outgoing.recipientNodeId.toHex(), budget.peerSessionKey))
                if (outgoing.state == DeliveryState.QUEUED) {
                    val updated = outgoing.copy(state = DeliveryState.RELAYED, updatedWallMs = clock.wallMs())
                    store.putOutgoing(updated)
                    emit(DtnEvent.OutgoingStateChanged(updated))
                }
            }
        }
    }

    // -------------------------------------------------------------- tombstones

    /**
     * Applies a tombstone only with local evidence (spec §28): a stored bundle or
     * seen entry whose deletion commitment it opens. Returns true when applied.
     */
    fun onTombstone(bytes: ByteArray): Boolean = synchronized(lock) {
        val tombstone = try {
            TombstoneV1.decode(bytes, config)
        } catch (_: MalformedInputException) {
            emit(DtnEvent.Rejected("malformed tombstone"))
            return false
        }
        if (store.tombstone(tombstone.ackOfBundleId) != null) return true // Replay: idempotent.
        val bundles = store.bundlesById(tombstone.ackOfBundleId)
        val seen = store.seenById(tombstone.ackOfBundleId)
        val matchingBundles = bundles.filter { tombstone.matches(it.bundle.deletionCommitment) }
        val evidence = matchingBundles.isNotEmpty() || seen.any { tombstone.matches(it.deletionCommitment) }
        if (!evidence) return false
        val ourLifetime = (bundles.map { it.remainingLifetimeMs(clock) } + seen.map { it.retainUntilWallMs - clock.wallMs() })
            .maxOrNull() ?: 0
        val retainMs = minOf(tombstone.remainingLifetimeMs, ourLifetime.coerceAtLeast(0), config.normalPrivateLifetimeMs)
        store.transaction {
            matchingBundles.forEach {
                store.deleteBundle(it.storageKey)
                emit(DtnEvent.BundleRemoved(it.storageKey.take(8), "tombstone"))
            }
            store.putTombstone(TombstoneRecord(tombstone.ackOfBundleId, tombstone.deletionSecret, clock.wallMs() + retainMs + config.seenGraceMs))
        }
        emit(DtnEvent.StoreChanged)
        true
    }

    // ------------------------------------------------------------- expiry/space

    /**
     * Expiry sweep (spec §30, audit #8): deletes expired bundles, persists re-based
     * ages, rolls back stale pending splits, purges old seen/tombstone rows.
     */
    fun sweep(): Int = synchronized(lock) {
        var removed = 0
        store.transaction {
            for (stored in store.allBundles()) {
                if (stored.isExpired(clock)) {
                    store.deleteBundle(stored.storageKey)
                    removed++
                    emit(DtnEvent.BundleRemoved(stored.storageKey.take(8), "expired"))
                    if (stored.origin == BundleOrigin.LOCAL) setOutgoingState(stored.bundle.bundleId, DeliveryState.EXPIRED)
                    continue
                }
                var updated = stored.copy(age = stored.age.rebased(clock))
                val pending = stored.pendingSplit
                if (pending != null && (pending.bootCount != clock.bootCount() ||
                        clock.elapsedMs() - pending.startedElapsedMs > config.pendingSplitTimeoutMs)
                ) {
                    // Unconfirmed: keep the tokens. This can overcount the budget (audit A).
                    updated = updated.copy(pendingSplit = null)
                }
                store.putBundle(updated)
            }
            // A sender record whose own copy vanished without expiry, tombstone or receipt has lost continuity.
            for (outgoing in store.allOutgoing()) {
                if (outgoing.state == DeliveryState.DELIVERED || outgoing.state == DeliveryState.EXPIRED ||
                    outgoing.state == DeliveryState.UNKNOWN
                ) continue
                if (store.bundlesById(outgoing.bundleId).isEmpty() && store.tombstone(outgoing.bundleId) == null) {
                    setOutgoingState(outgoing.bundleId, DeliveryState.UNKNOWN)
                }
            }
            store.purgeSeen(clock.wallMs())
            store.purgeTombstones(clock.wallMs())
        }
        if (removed > 0) emit(DtnEvent.StoreChanged)
        removed
    }

    private fun setOutgoingState(bundleId: ByteArray, state: DeliveryState) {
        val outgoing = store.outgoing(bundleId) ?: return
        if (outgoing.state == state || outgoing.state == DeliveryState.DELIVERED) return
        val updated = outgoing.copy(state = state, updatedWallMs = clock.wallMs())
        store.putOutgoing(updated)
        emit(DtnEvent.OutgoingStateChanged(updated))
    }

    private fun hasRoomFor(bytes: Long, peerSessionKey: String): Boolean =
        store.bundleBytesFromPeerSession(peerSessionKey) + bytes <= config.maxStoredBytesPerPeerSession &&
            (store.totalBundleBytes() + bytes <= config.maxStoredBytes || evictionCandidates().isNotEmpty())

    /**
     * Storage pressure (spec §31): expired → low-priority normal relay copies,
     * oldest first → urgent relay copies. LOCAL-origin bundles are never evicted.
     */
    private fun makeRoomFor(bytes: Long, peerSessionKey: String): Boolean {
        if (store.bundleBytesFromPeerSession(peerSessionKey) + bytes > config.maxStoredBytesPerPeerSession) return false
        val candidates = evictionCandidates().iterator()
        while (store.totalBundleBytes() + bytes > config.maxStoredBytes || store.allBundles().size >= config.maxStoredBundles) {
            if (!candidates.hasNext()) return false
            val victim = candidates.next()
            store.deleteBundle(victim.storageKey)
            emit(DtnEvent.BundleRemoved(victim.storageKey.take(8), "evicted"))
        }
        return true
    }

    private fun evictionCandidates(): List<StoredBundle> = store.allBundles()
        .filter { it.origin == BundleOrigin.RELAY }
        .sortedWith(
            compareByDescending<StoredBundle> { it.isExpired(clock) }
                .thenBy { it.bundle.priority.wire }
                .thenByDescending { it.age.effectiveAgeMs(clock) },
        )

    // ------------------------------------------------------------------ queries

    fun outgoingMessages(): List<OutgoingMessage> = synchronized(lock) { store.allOutgoing().sortedByDescending { it.createdWallMs } }
    fun deliveredMessages(): List<DeliveredMessage> = synchronized(lock) { store.allDelivered().sortedByDescending { it.receivedWallMs } }
    fun storedBundles(): List<StoredBundle> = synchronized(lock) { store.allBundles() }
}
