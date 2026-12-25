package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/**
 * The signed pass of a real app. It says "this phone ran the real iTantra", never that a person is
 * safe. It carries no name and no phone ID, and is only ever sent inside an encrypted connection.
 *
 * Layout: magic 4, issuer key id 4, serial 16, last day 4, holder key 65, issuer signature 64.
 */
class AppPass private constructor(val bytes: ByteArray) {
    val issuerId: ByteArray get() = bytes.copyOfRange(4, 8)
    val lastDay: Int get() = ByteBuffer.wrap(bytes, 24, 4).int
    val holder: ByteArray get() = bytes.copyOfRange(28, BODY)

    companion object {
        private val MAGIC = "iTP1".toByteArray(Charsets.US_ASCII)
        private const val BODY = 93
        const val SIZE = BODY + Primitives.SIGNATURE_BYTES

        /** A pass signed by one of [issuers], or null. Says nothing yet about who is showing it. */
        fun read(bytes: ByteArray, issuers: List<ByteArray>): AppPass? {
            if (bytes.size != SIZE || !bytes.copyOf(4).contentEquals(MAGIC)) return null
            val pass = AppPass(bytes.copyOf())
            val issuer = issuers.firstOrNull { Primitives.sha256(it).copyOf(4).contentEquals(pass.issuerId) } ?: return null
            val signed = Primitives.ed25519Verify(issuer, Domains.PASS_ISSUED, bytes.copyOf(BODY), bytes.copyOfRange(BODY, SIZE))
            return if (signed) pass else null
        }
    }
}

/** This phone's own pass and the hardware key it belongs to. */
interface PassHolder {
    val pass: ByteArray?
    /** SHA256withECDSA with the hardware key, or null when the key is gone. */
    fun sign(data: ByteArray): ByteArray?

    object None : PassHolder {
        override val pass: ByteArray? = null
        override fun sign(data: ByteArray): ByteArray? = null
    }
}

class PassCheck(
    /** Public keys of the issuers this build accepts. A release build has only the real one. */
    private val issuers: List<ByteArray>,
    /** When this build was made. A phone whose clock says it is earlier has a wrong clock. */
    private val builtWallMs: Long = 0,
) {
    /** True when the phone at the other end of [channel] holds a good pass and the key that goes with it. */
    fun isReal(pass: ByteArray, proof: ByteArray, channel: ByteArray, theyCalled: Boolean, nowWallMs: Long, ownPass: ByteArray?): Boolean {
        val read = AppPass.read(pass, issuers) ?: return false
        // My own pass, sent back to me.
        if (ownPass != null && ownPass.size == AppPass.SIZE && AppPass.read(ownPass, issuers)?.holder.contentEquals(read.holder)) return false
        val clockIsWrong = nowWallMs < builtWallMs
        if (!clockIsWrong && nowWallMs / DAY_MS > read.lastDay) return false
        return runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey(read.holder))
                update(proofBytes(channel, theyCalled))
                verify(proof)
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60_000

        /** Says which end of the connection is speaking, so that a phone's own proof cannot be sent back to it. */
        fun proofBytes(channel: ByteArray, byCaller: Boolean): ByteArray = Domains.PASS_PROOF + channel + (if (byCaller) 1 else 0).toByte()

        fun rawKey(key: PublicKey): ByteArray {
            val point = (key as ECPublicKey).w
            fun fixed(n: BigInteger) = n.toByteArray().let { b -> if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }
            return byteArrayOf(4) + fixed(point.affineX) + fixed(point.affineY)
        }

        private fun publicKey(raw: ByteArray): PublicKey {
            require(raw.size == 65 && raw[0].toInt() == 4)
            val curve = AlgorithmParameters.getInstance("EC").run {
                init(ECGenParameterSpec("secp256r1"))
                getParameterSpec(ECParameterSpec::class.java)
            }
            val x = BigInteger(1, raw.copyOfRange(1, 33))
            val y = BigInteger(1, raw.copyOfRange(33, 65))
            return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
        }
    }
}
