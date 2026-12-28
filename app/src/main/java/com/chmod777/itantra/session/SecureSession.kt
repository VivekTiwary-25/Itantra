package com.chmod777.itantra.session

import com.chmod777.itantra.crypto.CryptoFailure
import com.chmod777.itantra.crypto.NoiseHandshake
import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.crypto.NoiseTransport
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.shortHex
import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.protocol.LinkFrameType
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.cbor.CborCodec
import com.chmod777.itantra.protocol.cbor.CborLimits
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.protocol.cbor.asMap
import com.chmod777.itantra.protocol.cbor.cborMap
import com.chmod777.itantra.protocol.cbor.int
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.transport.LinkClosedException
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.PeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** Capabilities exchanged inside Noise messages 2 and 3. */
data class PeerCapabilities(val protocolMajor: Int, val flags: Int) {
    val relaysBundles: Boolean get() = flags and FLAG_DTN_RELAY != 0
    val availableToHelp: Boolean get() = flags and FLAG_SOS_RESPONDER != 0
    /** Long range is switched on there, and that phone can do it. Versions before 1.3 never say so. */
    val longRange: Boolean get() = flags and FLAG_LONG_RANGE != 0
    val receiving: SosReceiving
        get() = when {
            !availableToHelp -> SosReceiving.OFF
            flags and FLAG_FIRST_RESPONDER != 0 -> SosReceiving.FIRST_RESPONDER
            else -> SosReceiving.NORMAL
        }

    fun encode(): ByteArray = CborCodec.encode(cborMap { put(1, protocolMajor); put(2, flags) })

    companion object {
        const val FLAG_DTN_RELAY = 0x01
        const val FLAG_SOS_RESPONDER = 0x02
        const val FLAG_FIRST_RESPONDER = 0x04
        const val FLAG_LONG_RANGE = 0x08

        fun flagsFor(receiving: SosReceiving): Int = when (receiving) {
            SosReceiving.OFF -> 0
            SosReceiving.NORMAL -> FLAG_SOS_RESPONDER
            SosReceiving.FIRST_RESPONDER -> FLAG_SOS_RESPONDER or FLAG_FIRST_RESPONDER
        }

        @Throws(MalformedInputException::class)
        fun decode(bytes: ByteArray): PeerCapabilities {
            val map = CborCodec.decode(bytes, CborLimits(maxInputBytes = 64, maxDepth = 1, maxContainerItems = 8)).asMap()
            return PeerCapabilities(map.int(1, 0..255), map.int(2, 0..0xFFFF))
        }
    }
}

class HandshakeFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * A Noise-XX-protected session over one [PeerLink] (spec §9). After [establish]
 * returns, every byte crossing the link is a Noise transport message.
 */
class SecureSession private constructor(
    val link: PeerLink,
    private val transport: NoiseTransport,
    private val inbound: ReceiveChannel<ByteArray>,
    val peerCapabilities: PeerCapabilities,
    val handshakeDurationNs: Long,
) {
    /** Session-scoped peer handle: hash of the peer's ephemeral-per-session Noise static key. */
    val peerSessionKey: String = Primitives.sha256(transport.remoteStaticKey).shortHex(12)

    /** Noise handshake hash, used for the SOS short authentication string (audit #6). */
    val handshakeHash: ByteArray get() = transport.handshakeHash.copyOf()

    private val sendMutex = Mutex()

    suspend fun send(plaintext: ByteArray) {
        sendMutex.withLock {
            val ciphertext = transport.encrypt(plaintext)
            val frame = LinkFrame(LinkFrameType.NOISE_TRANSPORT, ciphertext).encode()
            if (SessionFaultInjection.consumeCorrupt()) frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 0x01).toByte()
            link.send(frame)
            if (SessionFaultInjection.consumeReplay()) link.send(frame)
        }
    }

    /**
     * Decrypted protocol frames. The first undecryptable, replayed or non-transport
     * frame closes the link: implicit Noise nonces cannot resynchronise.
     */
    fun incoming(): Flow<ByteArray> = flow {
        for (raw in inbound) {
            val plaintext = try {
                val frame = LinkFrame.decode(raw)
                if (frame.type != LinkFrameType.NOISE_TRANSPORT) throw MalformedInputException("non-transport frame after handshake")
                transport.decrypt(frame.body)
            } catch (e: Exception) {
                if (e !is CryptoFailure && e !is MalformedInputException) throw e
                link.close()
                throw SessionTerminatedException("session closed: ${e.message}")
            }
            emit(plaintext)
        }
    }

    suspend fun close() {
        inbound.cancel()
        link.close()
        transport.destroy()
    }

    /** The other phone does not answer any more, but may still hear that this is over. */
    suspend fun endUnanswered() {
        link.endUnanswered()
        close()
    }

    companion object {
        /**
         * Runs the XX handshake on a READY link. The link's [LinkRole.INITIATOR] side is
         * the Noise initiator. Throws [HandshakeFailedException] on timeout or any failure;
         * the caller then closes the link.
         */
        suspend fun establish(
            link: PeerLink,
            scope: CoroutineScope,
            staticKey: NoiseStaticKey,
            localCapabilities: PeerCapabilities,
            config: ProtocolConfig,
            monotonicNs: () -> Long,
        ): SecureSession {
            val started = monotonicNs()
            val inbound = link.incomingFrames().produceIn(scope)
            val handshake = NoiseHandshake(link.role, staticKey, localCapabilities.encode())
            try {
                var peerPayload: ByteArray? = null
                withTimeout(config.noiseHandshakeAtMostMs) {
                    while (!handshake.isComplete) {
                        if (handshake.needsWrite) {
                            link.send(LinkFrame(LinkFrameType.NOISE_HANDSHAKE, handshake.writeMessage()).encode())
                        } else if (handshake.needsRead) {
                            val frame = LinkFrame.decode(withTimeout(config.noiseHandshakeTimeoutMs) { inbound.receive() })
                            if (frame.type != LinkFrameType.NOISE_HANDSHAKE) {
                                throw MalformedInputException("expected Noise handshake, got ${frame.type}")
                            }
                            val payload = handshake.readMessage(frame.body)
                            if (payload.isNotEmpty()) peerPayload = payload
                        } else {
                            throw CryptoFailure("Noise handshake entered a failed state")
                        }
                    }
                }
                val capabilities = PeerCapabilities.decode(
                    peerPayload ?: throw MalformedInputException("peer sent no capability payload"),
                )
                if (capabilities.protocolMajor != config.protocolMajor) {
                    throw MalformedInputException("peer speaks protocol ${capabilities.protocolMajor}")
                }
                return SecureSession(link, handshake.finish(), inbound, capabilities, monotonicNs() - started)
            } catch (e: Exception) {
                handshake.destroy()
                inbound.cancel()
                if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                throw HandshakeFailedException("Noise XX failed: ${e.javaClass.simpleName}: ${e.message}", e)
            }
        }
    }
}

class SessionTerminatedException(message: String) : LinkClosedException(message)

/**
 * Physical-validation fault switches. All default to off and nothing in the
 * production app sets them; only the debug-build validation receiver does, to prove
 * over a real radio that a modified or replayed Noise frame is rejected.
 */
object SessionFaultInjection {
    @Volatile private var corruptNext = false
    @Volatile private var replayNext = false

    /** Short IDs of phones to treat as out of range, so that a hop can be tried with all phones on one desk. */
    @Volatile var outOfRange: Set<String> = emptySet()

    /** As if Android had not said that the other phone's services changed. */
    @Volatile var missServiceChanges = false

    /** As if this phone could not do long range, or said that it can and then did nothing, or lost the connection over it. */
    @Volatile var longRange = LongRangeFault.NONE
    enum class LongRangeFault { NONE, CANNOT, IGNORES, BREAKS }

    fun armCorruptNextFrame() { corruptNext = true }
    fun armReplayNextFrame() { replayNext = true }

    internal fun consumeCorrupt(): Boolean = corruptNext.also { if (it) corruptNext = false }
    internal fun consumeReplay(): Boolean = replayNext.also { if (it) replayNext = false }
}
