package com.chmod777.itantra.protocol

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.protocol.cbor.Cbor
import com.chmod777.itantra.protocol.cbor.CborCodec
import com.chmod777.itantra.protocol.cbor.CborLimits
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.protocol.cbor.array
import com.chmod777.itantra.protocol.cbor.asMap
import com.chmod777.itantra.protocol.cbor.bool
import com.chmod777.itantra.protocol.cbor.bytes
import com.chmod777.itantra.protocol.cbor.bytesUpTo
import com.chmod777.itantra.protocol.cbor.cborMap
import com.chmod777.itantra.protocol.cbor.int
import com.chmod777.itantra.protocol.cbor.requireOnlyKeys
import com.chmod777.itantra.protocol.cbor.text
import com.chmod777.itantra.protocol.cbor.uint
import com.chmod777.itantra.rules.HelpState

/**
 * Protocol frames carried only inside Noise transport messages (spec §24–§29, §36–§42).
 * Encoding: canonical CBOR map, key 0 = frame type. Every field is bounded on decode.
 */
sealed interface ProtocolFrame {
    val type: FrameType

    fun encode(): ByteArray = CborCodec.encode(toMap())
    fun toMap(): Cbor.Map

    companion object {
        @Throws(MalformedInputException::class)
        fun decode(bytes: ByteArray, config: ProtocolConfig): ProtocolFrame {
            val map = CborCodec.decode(
                bytes,
                CborLimits(
                    maxInputBytes = config.maxLinkFrameBytes,
                    maxDepth = 3,
                    maxContainerItems = maxOf(config.inventoryPageSize, config.maxWantsPerEncounterRound, 16),
                    maxTotalItems = 1 + 16 + maxOf(config.inventoryPageSize, config.maxWantsPerEncounterRound) * 10,
                ),
            ).asMap()
            val type = FrameType.fromWire(map.uint(0)) ?: throw MalformedInputException("unknown frame type")
            return type.decoder(map, config)
        }
    }
}

enum class FrameType(val wire: Int, val decoder: (Cbor.Map, ProtocolConfig) -> ProtocolFrame) {
    INVENTORY(1, InventoryFrame::decode),
    INVENTORY_END(2, InventoryEndFrame::decode),
    WANT(3, WantFrame::decode),
    BUNDLE(4, BundleFrame::decode),
    BUNDLE_ACK(5, BundleAckFrame::decode),
    TOMBSTONE(6, TombstoneFrame::decode),
    SOS_OFFER(10, SosOfferFrame::decode),
    SOS_ACCEPT(11, SosAcceptFrame::decode),
    SOS_DECLINE(12, SosSimpleFrame::decode),
    SOS_CONFIRM(13, SosSimpleFrame::decode),
    SOS_CHAT(15, SosChatFrame::decode),
    SOS_END(16, SosSimpleFrame::decode),
    SOS_CANCEL(18, SosCancelFrame::decode),
    /** Helper: "still going". Renews the promise made by accepting. */
    SOS_GOING(19, SosSimpleFrame::decode),
    PROBE(20, ProbeFrame::decode),
    PROBE_ECHO(21, ProbeEchoFrame::decode),
    /** Asker: "Helper is here". */
    SOS_ARRIVED(23, SosSimpleFrame::decode),
    SOS_CODE(24, SosCodeFrame::decode),
    /** Asker: what they have said so far. */
    SOS_WORDS(25, SosWordsFrame::decode),
    /** Asker to everyone who is not the helper: is somebody helping? */
    SOS_STATE(26, SosStateFrame::decode),
    /** Either side: "I have your lines up to here". Also the receipt for an offer. */
    SOS_SYNC(27, SosSyncFrame::decode),
    /** After either phone restarted: proof, both ways, of being the same two phones. */
    SOS_RESUME(28, SosResumeFrame::decode),
    /** Helper: "this is the key to make your block tag with". */
    SOS_BLOCK_KEY(29, BlockKeyFrame::decode),
    /** Asker: the tag, so that a block survives a reinstall. */
    SOS_BLOCK_TAG(30, SosBlockTagFrame::decode),

    /** The signed pass of a real app, with proof that it belongs to this phone and this connection. */
    APP_PASS(40, AppPassFrame::decode),
    PERSON_BLOCK_KEY_ASK(41, PersonSimpleFrame::decode),
    PERSON_BLOCK_KEY(42, BlockKeyFrame::decode),
    /** "Are you the one showing this code?" */
    PERSON_CODE_ASK(43, PersonCodeFrame::decode),
    /** "Yes, that is me", signed by the identity in the code. */
    PERSON_CODE_SHOWN(44, PersonCodeFrame::decode),
    /** "That code is used up or too old." */
    PERSON_CODE_REFUSED(45, PersonCodeFrame::decode),
    /** "I have added you." */
    PERSON_CODE_DONE(46, PersonCodeFrame::decode),
    /** Who I am: with a scanned code, asking a stranger, or saying yes to one. */
    PERSON_CARD(47, PersonCardFrame::decode),
    /** What a phone with its "People nearby" page open is called. */
    PERSON_NEARBY(48, PersonNearbyFrame::decode),
    /** Between two people who have just added each other. */
    PERSON_BLOCK_TAG(49, PersonBlockTagFrame::decode);

    companion object {
        fun fromWire(value: Long): FrameType? = entries.firstOrNull { it.wire.toLong() == value }
    }
}

internal fun Cbor.Map.expectType(type: FrameType) {
    if (uint(0) != type.wire.toLong()) throw MalformedInputException("frame type mismatch")
}

// ---------------------------------------------------------------- DTN frames

enum class WantMode(val wire: Int) {
    RELAY(1),
    DESTINATION(2);

    companion object {
        fun fromWire(v: Long) = entries.firstOrNull { it.wire.toLong() == v } ?: throw MalformedInputException("bad want mode")
    }
}

/** Plaintext-free bundle summary (spec §24). `ciphertextHash` makes dedupe (id, hash) (audit #4). */
class BundleSummary(
    val bundleId: ByteArray,
    val ciphertextHash: ByteArray,
    val destinationTag: ByteArray,
    val kind: BundleKind,
    val priority: Priority,
    val remainingLifetimeMs: Long,
    val payloadSize: Int,
    val copyTokens: Int,
) {
    fun toCbor(): Cbor.Map = cborMap {
        put(1, bundleId)
        put(2, ciphertextHash)
        put(3, destinationTag)
        put(4, kind.wire)
        put(5, priority.wire)
        put(6, remainingLifetimeMs)
        put(7, payloadSize)
        put(8, copyTokens)
    }

    companion object {
        fun fromCbor(value: Cbor, config: ProtocolConfig): BundleSummary {
            val map = value.asMap()
            map.requireOnlyKeys(1, 2, 3, 4, 5, 6, 7, 8)
            map.int(4, BundleKind.PRIVATE.wire..BundleKind.PRIVATE.wire)
            return BundleSummary(
                bundleId = map.bytes(1, ID_BYTES),
                ciphertextHash = map.bytes(2, HASH_BYTES),
                destinationTag = map.bytes(3, ID_BYTES),
                kind = BundleKind.PRIVATE,
                priority = Priority.fromWire(map.uint(5)) ?: throw MalformedInputException("bad priority"),
                remainingLifetimeMs = map.uint(6, 0..config.normalPrivateLifetimeMs),
                payloadSize = map.int(7, 1..config.maxCiphertextBytes),
                copyTokens = map.int(8, 0..config.urgentPrivateCopyBudget.coerceAtLeast(config.normalPrivateCopyBudget)),
            )
        }
    }
}

class InventoryFrame(val roundId: Long, val pageIndex: Int, val summaries: List<BundleSummary>) : ProtocolFrame {
    override val type = FrameType.INVENTORY
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, roundId)
        put(2, pageIndex)
        put(3, Cbor.Arr(summaries.map { it.toCbor() }))
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): InventoryFrame {
            map.expectType(FrameType.INVENTORY)
            map.requireOnlyKeys(0, 1, 2, 3)
            return InventoryFrame(
                roundId = map.uint(1, 0..0xFFFF_FFFFL),
                pageIndex = map.int(2, 0 until config.maxInventoryPages),
                summaries = map.array(3, config.inventoryPageSize).map { BundleSummary.fromCbor(it, config) },
            )
        }
    }
}

class InventoryEndFrame(val roundId: Long, val totalPages: Int) : ProtocolFrame {
    override val type = FrameType.INVENTORY_END
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, roundId)
        put(2, totalPages)
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): InventoryEndFrame {
            map.expectType(FrameType.INVENTORY_END)
            map.requireOnlyKeys(0, 1, 2)
            return InventoryEndFrame(map.uint(1, 0..0xFFFF_FFFFL), map.int(2, 0..config.maxInventoryPages))
        }
    }
}

class WantEntry(val bundleId: ByteArray, val ciphertextHash: ByteArray, val mode: WantMode)

class WantFrame(val roundId: Long, val wants: List<WantEntry>) : ProtocolFrame {
    override val type = FrameType.WANT
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, roundId)
        put(2, Cbor.Arr(wants.map { cborMap { put(1, it.bundleId); put(2, it.ciphertextHash); put(3, it.mode.wire) } }))
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): WantFrame {
            map.expectType(FrameType.WANT)
            map.requireOnlyKeys(0, 1, 2)
            return WantFrame(
                roundId = map.uint(1, 0..0xFFFF_FFFFL),
                wants = map.array(2, config.maxWantsPerEncounterRound).map {
                    val entry = it.asMap()
                    entry.requireOnlyKeys(1, 2, 3)
                    WantEntry(entry.bytes(1, ID_BYTES), entry.bytes(2, HASH_BYTES), WantMode.fromWire(entry.uint(3)))
                },
            )
        }
    }
}

/** One bundle transfer. `immutableBytes` is exactly [PrivateBundleV1.encodeImmutable]. */
class BundleFrame(val mode: WantMode, val immutableBytes: ByteArray, val relayState: RelayState) : ProtocolFrame {
    override val type = FrameType.BUNDLE
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, mode.wire)
        put(2, immutableBytes)
        put(3, relayState.copyTokens)
        put(4, relayState.hopCount)
        put(5, relayState.accumulatedAgeMs)
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): BundleFrame {
            map.expectType(FrameType.BUNDLE)
            map.requireOnlyKeys(0, 1, 2, 3, 4, 5)
            return BundleFrame(
                mode = WantMode.fromWire(map.uint(1)),
                immutableBytes = map.bytesUpTo(2, config.maxCiphertextBytes + 256, minSize = 1),
                relayState = RelayState(
                    copyTokens = map.int(3, 0..maxOf(config.urgentPrivateCopyBudget, config.normalPrivateCopyBudget)),
                    hopCount = map.int(4, 0..255),
                    accumulatedAgeMs = map.uint(5),
                ),
            )
        }
    }
}

/**
 * Hop acknowledgement. It means only "I persisted / already had / refused these
 * bytes" (spec §20). It is NEVER evidence of delivery to the end recipient.
 */
enum class AckStatus(val wire: Int) {
    PERSISTED(1),
    ALREADY_HAVE(2),
    REJECTED(3),
    TOMBSTONED(4),
    ACCEPTED_AS_DESTINATION_ATTEMPT(5);

    companion object {
        fun fromWire(v: Long) = entries.firstOrNull { it.wire.toLong() == v } ?: throw MalformedInputException("bad ack status")
    }
}

class BundleAckFrame(val bundleId: ByteArray, val ciphertextHash: ByteArray, val status: AckStatus) : ProtocolFrame {
    override val type = FrameType.BUNDLE_ACK
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, bundleId)
        put(2, ciphertextHash)
        put(3, status.wire)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): BundleAckFrame {
            map.expectType(FrameType.BUNDLE_ACK)
            map.requireOnlyKeys(0, 1, 2, 3)
            return BundleAckFrame(map.bytes(1, ID_BYTES), map.bytes(2, HASH_BYTES), AckStatus.fromWire(map.uint(3)))
        }
    }
}

class TombstoneFrame(val tombstoneBytes: ByteArray) : ProtocolFrame {
    override val type = FrameType.TOMBSTONE
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, tombstoneBytes)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): TombstoneFrame {
            map.expectType(FrameType.TOMBSTONE)
            map.requireOnlyKeys(0, 1)
            return TombstoneFrame(map.bytesUpTo(1, 128, minSize = 1))
        }
    }
}

// ---------------------------------------------------------------- SOS frames

enum class SosCategory(val wire: Int, val label: String) {
    MEDICAL(1, "Medical"),
    TRAPPED(2, "Trapped"),
    UNSAFE(3, "Unsafe"),
    COMMUNICATION(4, "Communication"),
    OTHER(5, "Other");

    companion object {
        fun fromWire(v: Long) = entries.firstOrNull { it.wire.toLong() == v } ?: throw MalformedInputException("bad SOS category")
    }
}

private const val SOS_LANGUAGE_MAX = 16

/**
 * "I need help", to one phone over one encrypted connection. The signature covers [channel], the
 * hash of that connection's handshake, so a phone that receives it cannot pass it on as its own.
 */
class SosOfferFrame(
    val sosId: ByteArray,
    /** Goes up when the sender asks loudly again. */
    val round: Int,
    val language: String,
    val ageMs: Long,
    val incidentPublicKey: ByteArray,
    val signature: ByteArray,
) : ProtocolFrame {
    override val type = FrameType.SOS_OFFER
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, round)
        put(3, language)
        put(4, ageMs)
        put(5, incidentPublicKey)
        put(6, signature)
    }

    fun signedBytes(channel: ByteArray) = signedBytes(sosId, round, language, incidentPublicKey, channel)

    companion object {
        const val MAX_AGE_MS = 30L * 24 * 60 * 60_000
        const val MAX_ROUND = 1_000

        fun signedBytes(sosId: ByteArray, round: Int, language: String, incidentPublicKey: ByteArray, channel: ByteArray): ByteArray =
            CborCodec.encode(cborMap { put(1, sosId); put(2, round); put(3, language); put(4, incidentPublicKey); put(5, channel) })

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosOfferFrame {
            map.expectType(FrameType.SOS_OFFER)
            map.requireOnlyKeys(0, 1, 2, 3, 4, 5, 6)
            return SosOfferFrame(
                sosId = map.bytes(1, ID_BYTES),
                round = map.int(2, 0..MAX_ROUND),
                language = map.text(3, SOS_LANGUAGE_MAX, minBytes = 1),
                ageMs = map.uint(4, 0..MAX_AGE_MS),
                incidentPublicKey = map.bytes(5, Primitives.KEY_BYTES),
                signature = map.bytes(6, Primitives.SIGNATURE_BYTES),
            )
        }
    }
}

/** Everything the sender has said so far. A later [sequence] replaces an earlier one. */
class SosWordsFrame(val sosId: ByteArray, val sequence: Long, val language: String, val category: SosCategory?, val text: String) : ProtocolFrame {
    override val type = FrameType.SOS_WORDS
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, sequence)
        put(3, language)
        put(4, category?.wire ?: 0)
        put(5, text)
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): SosWordsFrame {
            map.expectType(FrameType.SOS_WORDS)
            map.requireOnlyKeys(0, 1, 2, 3, 4, 5)
            return SosWordsFrame(
                sosId = map.bytes(1, ID_BYTES),
                sequence = map.uint(2, 0..0xFFFF_FFFFL),
                language = map.text(3, SOS_LANGUAGE_MAX, minBytes = 1),
                category = map.uint(4).takeIf { it != 0L }?.let(SosCategory::fromWire),
                text = map.text(5, config.sosChatTextMaxBytes),
            )
        }
    }
}

/** Helper: "I'm coming". The secret lets the same helper return after a restart. */
class SosAcceptFrame(val sosId: ByteArray, val resumeSecret: ByteArray) : ProtocolFrame {
    override val type = FrameType.SOS_ACCEPT
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, resumeSecret)
    }

    companion object {
        const val SECRET_BYTES = 32

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosAcceptFrame {
            map.expectType(FrameType.SOS_ACCEPT)
            map.requireOnlyKeys(0, 1, 2)
            return SosAcceptFrame(map.bytes(1, ID_BYTES), map.bytes(2, SECRET_BYTES))
        }
    }
}

/**
 * Proof of knowing the secret from the accept. The helper sends one and the sender answers with its
 * own, so neither can be fooled. Each is made for one connection and one direction only, so whoever
 * sees it can neither use it elsewhere nor send it back.
 */
class SosResumeFrame(val sosId: ByteArray, val proof: ByteArray) : ProtocolFrame {
    override val type = FrameType.SOS_RESUME
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, proof)
    }

    companion object {
        private const val PROOF_BYTES = 32

        fun proof(fromHelper: Boolean, sosId: ByteArray, secret: ByteArray, channel: ByteArray) =
            Primitives.sha256(Domains.SOS_RESUME, byteArrayOf(if (fromHelper) 1 else 2), sosId, secret, channel)

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosResumeFrame {
            map.expectType(FrameType.SOS_RESUME)
            map.requireOnlyKeys(0, 1, 2)
            return SosResumeFrame(map.bytes(1, ID_BYTES), map.bytes(2, PROOF_BYTES))
        }
    }
}

class SosStateFrame(val sosId: ByteArray, val help: HelpState) : ProtocolFrame {
    override val type = FrameType.SOS_STATE
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, help.ordinal)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosStateFrame {
            map.expectType(FrameType.SOS_STATE)
            map.requireOnlyKeys(0, 1, 2)
            return SosStateFrame(map.bytes(1, ID_BYTES), HelpState.entries[map.int(2, HelpState.entries.indices)])
        }
    }
}

class SosSyncFrame(val sosId: ByteArray, val nextSequence: Long) : ProtocolFrame {
    override val type = FrameType.SOS_SYNC
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, nextSequence)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosSyncFrame {
            map.expectType(FrameType.SOS_SYNC)
            map.requireOnlyKeys(0, 1, 2)
            return SosSyncFrame(map.bytes(1, ID_BYTES), map.uint(2, 0..0xFFFF_FFFFL))
        }
    }
}

/** SOS control frames that carry only the incident ID. */
class SosSimpleFrame(override val type: FrameType, val sosId: ByteArray) : ProtocolFrame {
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
    }

    companion object {
        // Not a stored set: this companion is initialised while FrameType's entries are still being built.
        private fun isSimple(type: FrameType) = when (type) {
            FrameType.SOS_DECLINE, FrameType.SOS_CONFIRM, FrameType.SOS_END,
            FrameType.SOS_GOING, FrameType.SOS_ARRIVED -> true
            else -> false
        }

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosSimpleFrame {
            val type = FrameType.fromWire(map.uint(0))?.takeIf { isSimple(it) }
                ?: throw MalformedInputException("not a simple SOS frame")
            map.requireOnlyKeys(0, 1)
            return SosSimpleFrame(type, map.bytes(1, ID_BYTES))
        }
    }
}

/** One step of the 6-digit code exchange. See `sos/CodeExchange`. */
class SosCodeFrame(val sosId: ByteArray, val step: Step, val value: ByteArray) : ProtocolFrame {
    enum class Step(val wire: Int) { COMMIT(1), NONCE(2), REVEAL(3) }

    override val type = FrameType.SOS_CODE
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, step.wire)
        put(3, value)
    }

    companion object {
        private const val VALUE_BYTES = 32

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosCodeFrame {
            map.expectType(FrameType.SOS_CODE)
            map.requireOnlyKeys(0, 1, 2, 3)
            val step = Step.entries.firstOrNull { it.wire.toLong() == map.uint(2) } ?: throw MalformedInputException("bad code step")
            return SosCodeFrame(map.bytes(1, ID_BYTES), step, map.bytes(3, VALUE_BYTES))
        }
    }
}

class SosChatFrame(val sosId: ByteArray, val sequence: Long, val language: String, val text: String) : ProtocolFrame {
    override val type = FrameType.SOS_CHAT
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, sequence)
        put(3, language)
        put(4, text)
    }

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): SosChatFrame {
            map.expectType(FrameType.SOS_CHAT)
            map.requireOnlyKeys(0, 1, 2, 3, 4)
            return SosChatFrame(
                sosId = map.bytes(1, ID_BYTES),
                sequence = map.uint(2, 0..0xFFFF_FFFFL),
                language = map.text(3, SOS_LANGUAGE_MAX, minBytes = 1),
                text = map.text(4, config.sosChatTextMaxBytes, minBytes = 1),
            )
        }
    }
}

/** "This SOS is over", signed by the SOS's own key, so only the person who sent it can say so. */
class SosCancelFrame(val sosId: ByteArray, val signature: ByteArray) : ProtocolFrame {
    override val type = FrameType.SOS_CANCEL
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, signature)
    }

    companion object {
        fun signedBytes(sosId: ByteArray): ByteArray = CborCodec.encode(cborMap { put(1, sosId) })

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosCancelFrame {
            map.expectType(FrameType.SOS_CANCEL)
            map.requireOnlyKeys(0, 1, 2)
            return SosCancelFrame(map.bytes(1, ID_BYTES), map.bytes(2, Primitives.SIGNATURE_BYTES))
        }
    }
}

// ---------------------------------------------------------------- Benchmark frames

/**
 * Diagnostic probe for transport benchmarking. Forwarded by relays while
 * `hopsRemaining > 0`; the last hop echoes. Timing is only ever measured on the
 * originator's monotonic clock, plus each relay's own local processing duration.
 */
class ProbeFrame(val probeId: ByteArray, val hopsRemaining: Int, val hopsTraversed: Int, val echoPayload: Boolean, val payload: ByteArray) :
    ProtocolFrame {
    override val type = FrameType.PROBE
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, probeId)
        put(2, hopsRemaining)
        put(3, hopsTraversed)
        put(4, echoPayload)
        put(5, payload)
    }

    companion object {
        const val PROBE_ID_BYTES = 8
        const val MAX_HOPS = 4

        fun decode(map: Cbor.Map, config: ProtocolConfig): ProbeFrame {
            map.expectType(FrameType.PROBE)
            map.requireOnlyKeys(0, 1, 2, 3, 4, 5)
            return ProbeFrame(
                probeId = map.bytes(1, PROBE_ID_BYTES),
                hopsRemaining = map.int(2, 0..MAX_HOPS),
                hopsTraversed = map.int(3, 0..MAX_HOPS),
                echoPayload = map.bool(4),
                payload = map.bytesUpTo(5, config.maxProbePayloadBytes),
            )
        }
    }
}

class ProbeEchoFrame(val probeId: ByteArray, val hopsTraversed: Int, val relayProcessingNs: List<Long>, val payload: ByteArray) : ProtocolFrame {
    override val type = FrameType.PROBE_ECHO
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, probeId)
        put(2, hopsTraversed)
        put(3, Cbor.Arr(relayProcessingNs.map { Cbor.UInt(it) }))
        put(4, payload)
    }

    fun withRelayProcessing(ns: Long) = ProbeEchoFrame(probeId, hopsTraversed, relayProcessingNs + ns, payload)

    companion object {
        fun decode(map: Cbor.Map, config: ProtocolConfig): ProbeEchoFrame {
            map.expectType(FrameType.PROBE_ECHO)
            map.requireOnlyKeys(0, 1, 2, 3, 4)
            return ProbeEchoFrame(
                probeId = map.bytes(1, ProbeFrame.PROBE_ID_BYTES),
                hopsTraversed = map.int(2, 0..ProbeFrame.MAX_HOPS),
                relayProcessingNs = map.array(3, ProbeFrame.MAX_HOPS * 2).map {
                    (it as? Cbor.UInt ?: throw MalformedInputException("bad relay timing")).value
                },
                payload = map.bytesUpTo(4, config.maxProbePayloadBytes),
            )
        }
    }
}
