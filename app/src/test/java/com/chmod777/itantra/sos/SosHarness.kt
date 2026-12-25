package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.ID_BYTES
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.protocol.SosOfferFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/** TEST DOUBLE: a live session whose sent frames are recorded instead of transmitted. */
class RecordingHandle(override val peerSessionKey: String, helper: Boolean = true) : SessionHandle {
    val sent = mutableListOf<ProtocolFrame>()
    override val linkId = "link-$peerSessionKey"
    override val transportKind = TransportKind.IN_MEMORY_TEST
    override val peerShortIdHex = peerSessionKey
    override val capabilities = PeerCapabilities(1, if (helper) PeerCapabilities.FLAG_SOS_RESPONDER else 0)
    override val handshakeHash = Primitives.sha256(peerSessionKey.toByteArray())
    override val openedAtNs = 0L
    override val negotiatedMtu: Int? = null
    override suspend fun sendFrame(frame: ProtocolFrame) { sent += frame }
    override suspend fun close() = Unit

    fun offers() = sent.filterIsInstance<SosOfferFrame>()
    fun simple(type: FrameType) = sent.filter { it is SosSimpleFrame && it.type == type }
}

/** One phone's real [SosManager] on virtual time, so fifteen minutes pass in milliseconds. */
@OptIn(ExperimentalCoroutinesApi::class)
class SosHarness(private val scope: TestScope, config: ProtocolConfig = ProtocolConfig.DEFAULT) {
    val clock = FakeClock()
    val live = mutableListOf<RecordingHandle>()
    val sos = SosManager(
        scope.backgroundScope, clock, config, MetricsSink.NONE,
        sessions = { live.toList() },
        rssiSamples = { listOf(-50, -52, -49) },
        helpersInRange = { live.map { it.peerShortIdHex } },
        prioritizeConnections = {},
    )

    fun join(key: String) = RecordingHandle(key).also { live += it }

    fun leave(handle: RecordingHandle) {
        live -= handle
        sos.onSessionClosed(handle)
        scope.runCurrent()
    }

    fun reopen(handle: RecordingHandle) {
        live += handle
        sos.onSessionOpened(handle)
        scope.runCurrent()
    }

    fun run(seconds: Int) = repeat(seconds) {
        clock.advance(1_000)
        scope.advanceTimeBy(1_000)
        scope.runCurrent()
    }

    suspend fun reply(handle: RecordingHandle, type: FrameType, sosId: ByteArray) {
        sos.onFrame(handle, SosSimpleFrame(type, sosId))
        scope.runCurrent()
    }
}

/** A correctly signed offer from some other phone. */
fun strangerOffer(seed: ByteArray = Primitives.randomBytes(32)): SosOfferFrame {
    val key = Primitives.ed25519PublicKey(seed)
    val id = Primitives.randomBytes(ID_BYTES)
    val signed = SosOfferFrame.signedBytes(id, SosCategory.OTHER, "hi", key)
    return SosOfferFrame(id, SosCategory.OTHER, "hi", 0, key, Primitives.ed25519Sign(seed, Domains.SOS_OFFER, signed))
}

fun SosOfferFrame.idHex() = sosId.toHex()
