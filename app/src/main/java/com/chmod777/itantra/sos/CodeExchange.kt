package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives

/**
 * The 6-digit code two people compare in person.
 *
 * A code taken only from the handshake hash is weak: someone in the middle can try many keys in
 * private until both sides happen to show the same six digits. So each side also adds a random
 * number, and the asking side commits to its number before it sees the other one. A person in the
 * middle then gets one blind guess in a million per run.
 *
 *   asker  -> helper   COMMIT  hash(session, sos, askerNonce)
 *   helper -> asker    NONCE   helperNonce
 *   asker  -> helper   REVEAL  askerNonce      (the helper checks it against the commitment)
 *
 * Every step is accepted once and only in order. Anything else ends the run without a code.
 */
class CodeExchange private constructor(
    private val asker: Boolean,
    private val handshakeHash: ByteArray,
    private val sosId: ByteArray,
    private val ownNonce: ByteArray,
) {
    private var commitment: ByteArray? = null
    private var finished = false

    /** Null until both numbers are known and checked. */
    var code: String? = null
        private set

    fun commit(): ByteArray {
        check(asker)
        return commitTo(ownNonce)
    }

    /** Helper: takes the commitment and returns the helper's number, or null if out of order. */
    fun onCommit(value: ByteArray): ByteArray? {
        if (asker || finished || commitment != null || value.size != NONCE_BYTES) return fail()
        commitment = value.copyOf()
        return ownNonce.copyOf()
    }

    /** Asker: takes the helper's number and returns the number to reveal, or null. */
    fun onNonce(value: ByteArray): ByteArray? {
        if (!asker || finished || value.size != NONCE_BYTES) return fail()
        finished = true
        code = digits(ownNonce, value)
        return ownNonce.copyOf()
    }

    /** Helper: the revealed number must match what was committed to. */
    fun onReveal(value: ByteArray): Boolean {
        val expected = commitment
        if (asker || finished || expected == null || !expected.contentEquals(commitTo(value))) {
            fail()
            return false
        }
        finished = true
        code = digits(value, ownNonce)
        return true
    }

    private fun fail(): ByteArray? {
        finished = true
        code = null
        return null
    }

    private fun commitTo(nonce: ByteArray) = Primitives.sha256(Domains.SOS_SAS_COMMIT, handshakeHash, sosId, nonce)

    private fun digits(askerNonce: ByteArray, helperNonce: ByteArray): String {
        val digest = Primitives.sha256(Domains.SOS_SAS, handshakeHash, sosId, askerNonce, helperNonce)
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (digest[i].toLong() and 0xFF)
        return "%06d".format(java.util.Locale.ROOT, java.lang.Long.remainderUnsigned(value, 1_000_000))
    }

    companion object {
        const val NONCE_BYTES = 32

        fun forAsker(handshakeHash: ByteArray, sosId: ByteArray) =
            CodeExchange(true, handshakeHash, sosId, Primitives.randomBytes(NONCE_BYTES))

        fun forHelper(handshakeHash: ByteArray, sosId: ByteArray) =
            CodeExchange(false, handshakeHash, sosId, Primitives.randomBytes(NONCE_BYTES))
    }
}
