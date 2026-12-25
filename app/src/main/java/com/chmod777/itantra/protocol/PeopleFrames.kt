package com.chmod777.itantra.protocol

import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.identity.IdentityCapsuleV1
import com.chmod777.itantra.identity.SignedCapsule
import com.chmod777.itantra.protocol.cbor.Cbor
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.protocol.cbor.bool
import com.chmod777.itantra.protocol.cbor.bytes
import com.chmod777.itantra.protocol.cbor.bytesUpTo
import com.chmod777.itantra.protocol.cbor.cborMap
import com.chmod777.itantra.protocol.cbor.int
import com.chmod777.itantra.protocol.cbor.requireOnlyKeys
import com.chmod777.itantra.protocol.cbor.text
import com.chmod777.itantra.protocol.cbor.uint

/** Adding people, block tags and the pass. Sent only inside an encrypted connection. */

const val BLOCK_TAG_BYTES = 16

/** The receiver's own key for block tags, signed for this one connection so that nobody can lend it. */
class BlockKeyFrame(override val type: FrameType, val sosId: ByteArray?, val publicKey: ByteArray, val signature: ByteArray) : ProtocolFrame {
    override fun toMap() = cborMap {
        put(0, type.wire)
        sosId?.let { put(1, it) }
        put(2, publicKey)
        put(3, signature)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): BlockKeyFrame {
            val sos = map.uint(0) == FrameType.SOS_BLOCK_KEY.wire.toLong()
            if (sos) map.requireOnlyKeys(0, 1, 2, 3) else map.requireOnlyKeys(0, 2, 3)
            return BlockKeyFrame(
                if (sos) FrameType.SOS_BLOCK_KEY else FrameType.PERSON_BLOCK_KEY,
                if (sos) map.bytes(1, ID_BYTES) else null,
                map.bytes(2, Primitives.KEY_BYTES),
                map.bytes(3, Primitives.SIGNATURE_BYTES),
            )
        }
    }
}

class SosBlockTagFrame(val sosId: ByteArray, val tag: ByteArray) : ProtocolFrame {
    override val type = FrameType.SOS_BLOCK_TAG
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, sosId)
        put(2, tag)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): SosBlockTagFrame {
            map.expectType(FrameType.SOS_BLOCK_TAG)
            map.requireOnlyKeys(0, 1, 2)
            return SosBlockTagFrame(map.bytes(1, ID_BYTES), map.bytes(2, BLOCK_TAG_BYTES))
        }
    }
}

class PersonBlockTagFrame(val tag: ByteArray) : ProtocolFrame {
    override val type = FrameType.PERSON_BLOCK_TAG
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, tag)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): PersonBlockTagFrame {
            map.expectType(FrameType.PERSON_BLOCK_TAG)
            map.requireOnlyKeys(0, 1)
            return PersonBlockTagFrame(map.bytes(1, BLOCK_TAG_BYTES))
        }
    }
}

class AppPassFrame(val pass: ByteArray, val proof: ByteArray) : ProtocolFrame {
    override val type = FrameType.APP_PASS
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, pass)
        put(2, proof)
    }

    companion object {
        private const val MAX_PROOF_BYTES = 80

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): AppPassFrame {
            map.expectType(FrameType.APP_PASS)
            map.requireOnlyKeys(0, 1, 2)
            return AppPassFrame(map.bytesUpTo(1, 256, minSize = 1), map.bytesUpTo(2, MAX_PROOF_BYTES, minSize = 1))
        }
    }
}

class PersonSimpleFrame(override val type: FrameType) : ProtocolFrame {
    override fun toMap() = cborMap { put(0, type.wire) }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): PersonSimpleFrame {
            map.requireOnlyKeys(0)
            return PersonSimpleFrame(FrameType.fromWire(map.uint(0))!!)
        }
    }
}

/** About one scanned code. [proof] is empty in the question, a signature in "shown", and a keyed hash otherwise. */
class PersonCodeFrame(override val type: FrameType, val codeId: ByteArray, val proof: ByteArray = ByteArray(0)) : ProtocolFrame {
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, codeId)
        put(2, proof)
    }

    companion object {
        const val CODE_ID_BYTES = 8

        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): PersonCodeFrame {
            map.requireOnlyKeys(0, 1, 2)
            return PersonCodeFrame(FrameType.fromWire(map.uint(0))!!, map.bytes(1, CODE_ID_BYTES), map.bytesUpTo(2, Primitives.SIGNATURE_BYTES))
        }
    }
}

/**
 * A person's own card. [signature] is made with the identity inside it, over this one connection and
 * [purpose], so a card cannot be passed on by whoever receives it.
 */
class PersonCardFrame(
    val purpose: Purpose,
    /** Which code this answers, for [Purpose.SCANNED]. Empty otherwise. */
    val codeId: ByteArray,
    val capsule: ByteArray,
    val signature: ByteArray,
    /** Knowledge of the code's secret, for [Purpose.SCANNED]. Empty otherwise. */
    val proof: ByteArray,
    /** Empty when this phone cannot make one. */
    val blockTag: ByteArray,
) : ProtocolFrame {
    enum class Purpose(val wire: Int) { SCANNED(1), ASK(2), YES(3) }

    override val type = FrameType.PERSON_CARD
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, purpose.wire)
        put(2, codeId)
        put(3, capsule)
        put(4, signature)
        put(5, proof)
        put(6, blockTag)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): PersonCardFrame {
            map.expectType(FrameType.PERSON_CARD)
            map.requireOnlyKeys(0, 1, 2, 3, 4, 5, 6)
            val purpose = Purpose.entries.firstOrNull { it.wire.toLong() == map.uint(1) } ?: throw MalformedInputException("bad purpose")
            val scanned = purpose == Purpose.SCANNED
            val tag = map.bytesUpTo(6, BLOCK_TAG_BYTES)
            if (tag.size != 0 && tag.size != BLOCK_TAG_BYTES) throw MalformedInputException("bad block tag")
            return PersonCardFrame(
                purpose, map.bytes(2, if (scanned) PersonCodeFrame.CODE_ID_BYTES else 0),
                map.bytesUpTo(3, SignedCapsule.MAX_ENCODED_BYTES, minSize = 1), map.bytes(4, Primitives.SIGNATURE_BYTES),
                map.bytes(5, if (scanned) 32 else 0), tag,
            )
        }
    }
}

class PersonNearbyFrame(val looking: Boolean, val name: String) : ProtocolFrame {
    override val type = FrameType.PERSON_NEARBY
    override fun toMap() = cborMap {
        put(0, type.wire)
        put(1, looking)
        put(2, name)
    }

    companion object {
        fun decode(map: Cbor.Map, @Suppress("UNUSED_PARAMETER") config: ProtocolConfig): PersonNearbyFrame {
            map.expectType(FrameType.PERSON_NEARBY)
            map.requireOnlyKeys(0, 1, 2)
            return PersonNearbyFrame(map.bool(1), map.text(2, IdentityCapsuleV1.MAX_DISPLAY_NAME_BYTES))
        }
    }
}
