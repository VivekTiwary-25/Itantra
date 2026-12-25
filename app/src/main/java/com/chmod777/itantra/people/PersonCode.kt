package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.identity.IdentityCapsuleV1
import com.chmod777.itantra.identity.SignedCapsule
import com.chmod777.itantra.protocol.PersonCodeFrame
import com.chmod777.itantra.protocol.cbor.CborCodec
import com.chmod777.itantra.protocol.cbor.CborLimits
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.protocol.cbor.asMap
import com.chmod777.itantra.protocol.cbor.bytes
import com.chmod777.itantra.protocol.cbor.bytesUpTo
import com.chmod777.itantra.protocol.cbor.cborMap
import com.chmod777.itantra.protocol.cbor.requireOnlyKeys
import java.util.Base64

/**
 * What the QR code holds: who I am, and a secret that works once and only for a few minutes. Knowing
 * the secret proves to the phone that shows it that it really was scanned.
 */
class PersonCode(val card: SignedCapsule, val secret: ByteArray, val shortId: ByteArray) {
    val id: ByteArray get() = idOf(secret)

    fun encode(): String = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(
        CborCodec.encode(
            cborMap {
                put(1, card.encode())
                put(2, secret)
                put(3, shortId)
            },
        ),
    )

    companion object {
        const val PREFIX = "ITANTRA2:"
        const val SECRET_BYTES = 16
        private const val MAX_CHARS = 800

        fun idOf(secret: ByteArray): ByteArray = Primitives.hmacSha256(secret, Domains.PERSON_CODE).copyOf(PersonCodeFrame.CODE_ID_BYTES)

        /** Checks everything that can be checked without the other phone. */
        @Throws(MalformedInputException::class)
        fun decode(text: String): Pair<PersonCode, IdentityCapsuleV1> {
            val trimmed = text.trim()
            if (!trimmed.startsWith(PREFIX)) throw MalformedInputException("not an iTantra code")
            if (trimmed.length > MAX_CHARS) throw MalformedInputException("code too long")
            val bytes = try {
                Base64.getUrlDecoder().decode(trimmed.removePrefix(PREFIX))
            } catch (_: IllegalArgumentException) {
                throw MalformedInputException("code is not base64url")
            }
            val map = CborCodec.decode(bytes, CborLimits(maxInputBytes = 600, maxDepth = 1, maxContainerItems = 3)).asMap()
            map.requireOnlyKeys(1, 2, 3)
            val card = SignedCapsule.decode(map.bytesUpTo(1, SignedCapsule.MAX_ENCODED_BYTES, minSize = 1))
            val code = PersonCode(card, map.bytes(2, SECRET_BYTES), map.bytesUpTo(3, 16))
            return code to card.verify()
        }
    }
}
