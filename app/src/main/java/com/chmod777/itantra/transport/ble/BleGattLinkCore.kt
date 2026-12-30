package com.chmod777.itantra.transport.ble

import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.protocol.LinkFrameType
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.LatePieces
import com.chmod777.itantra.rules.LinkPhy
import com.chmod777.itantra.rules.LongRangeLink
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.StepPatience
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.transport.LinkClosedException
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.PeerLink
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer

/**
 * Shared machinery for both GATT roles (spec §7, audit H):
 * - one outstanding GATT write/indication per connection, awaited with a timeout;
 * - application fragmentation sized to the negotiated MTU;
 * - bounded reassembly; complete frames only are passed upward;
 * - a plaintext HELLO carrying only the advertised short ID, then READY.
 *
 * Subclasses implement [startFragmentWrite] (client: characteristic write with
 * response; server: indication) and call [onFragmentWriteComplete] /
 * [onFragmentReceived] from their Android callbacks.
 */
abstract class BleGattLinkCore(
    final override val role: LinkRole,
    protected val config: ProtocolConfig,
    protected val clock: DtnClock,
    protected val metrics: MetricsSink,
    private val localShortId: ByteArray,
    initialPeerShortId: ByteArray?,
) : PeerLink {
    final override val transportKind = TransportKind.BLE_GATT
    final override val linkId: String = "ble-" + (if (role == LinkRole.INITIATOR) "c-" else "s-") + Primitives.randomBytes(3).toHex()
    final override val maxFrameBytes: Int get() = config.maxLinkFrameBytes

    protected val mutableState = MutableStateFlow(PeerLink.State.IDLE)
    final override val stateFlow: StateFlow<PeerLink.State> = mutableState

    @Volatile private var peerShortId: ByteArray? = initialPeerShortId
    final override val peerSessionId: ByteArray get() = peerShortId ?: ByteArray(LinkFrame.SHORT_ID_BYTES)

    // Set by [BleLinkManager] before the link is handed on.
    @Volatile private var givenName: String? = null
    final override var peerName: String
        get() = givenName ?: peerSessionId.toHex()
        internal set(value) { givenName = value }
    @Volatile private var device: String? = null
    final override var sourceKey: String
        get() = device ?: peerName
        internal set(value) { device = value }
    /** True until the handshake is done. */
    @Volatile internal var greeting = true
        private set
    final override fun greeted() { greeting = false }
    @Volatile internal var onReplaces: (BleGattLinkCore) -> Boolean = { true }
    final override fun replaces(older: PeerLink): Boolean = (older as? BleGattLinkCore)?.let(onReplaces) ?: true

    @Volatile protected var attMtu: Int = GattProfile.DEFAULT_ATT_MTU
    final override val negotiatedMtu: Int? get() = attMtu

    private val longRange = LongRangeLink(PlanConfig.DEFAULT, caller = role == LinkRole.INITIATOR)
    final override val phy: LinkPhy get() = longRange.inUse
    /** What the handshake said. Null: it is not done yet. */
    @Volatile internal var longRangeAgreed: Boolean? = null
        private set
    final override fun onLongRangeAgreed(both: Boolean) { longRangeAgreed = both }
    /** Made on long range from the start, because nothing else reached that far. */
    internal open val byLongRange get() = false
    /** What the end of this connection says about long range with that phone. */
    internal fun longRangeEnd(): LongRangeLink.End = if (byLongRange || !broke) LongRangeLink.End.NOTHING else longRange.end(clock.elapsedMs())

    /** Asks Android to change how this connection sends. The answer comes to [onPhyReported], or never. */
    protected abstract fun askPhy(coded: Boolean)
    protected abstract fun readPhy()

    /** Once a second. [on]: the switch in this phone now. [mayAsk]: changing did not break the last connections to this phone. */
    internal fun tickLongRange(on: Boolean, mayAsk: Boolean) {
        val agreed = longRangeAgreed ?: return
        if (state != PeerLink.State.READY || !mayAsk && phy != LinkPhy.LONG) return
        longRange.agreed(agreed && on)
        val step = longRange.tick(clock.elapsedMs())
        if (step == LongRangeLink.Step.NOTHING) return
        mark("long_range_step", mapOf("how" to step.name))
        // Whatever goes wrong here, the connection itself is as it was.
        runCatching {
            when (step) {
                LongRangeLink.Step.ASK_LONG -> askPhy(coded = true)
                LongRangeLink.Step.ASK_NORMAL -> askPhy(coded = false)
                else -> readPhy()
            }
        }.onFailure { mark("long_range_refused", mapOf("cause" to it.javaClass.simpleName)) }
    }

    /** Android callback thread: what the radio really uses, by Android's numbers (1 and 2 are normal, 3 is Coded). */
    protected fun onPhyReported(tx: Int, rx: Int, status: Int, asked: Boolean) {
        mark("phy", mapOf("tx" to tx, "rx" to rx, "status" to status, "how" to if (asked) "read" else "changed"))
        if (status != 0) return
        longRange.onPhy(tx == PHY_CODED, rx == PHY_CODED)
        onPhyKnown(phy)
    }

    protected open fun onPhyKnown(phy: LinkPhy) = Unit

    /** Once a second. Only the phone that made the connection can say how fast it is, see rules/LinkPace. */
    internal open fun tickPace(sos: Boolean, live: Boolean) = Unit
    protected open fun onPieceReceived(bytes: Int, complete: Boolean) = Unit
    protected val sending: Boolean get() = sendMutex.isLocked

    private val connectionSessionId = ByteBuffer.wrap(Primitives.randomBytes(4)).int
    private var nextFrameId = 0
    private val reassembler = FragmentReassembler(config)
    private val inbound = Channel<ByteArray>(capacity = 64)
    private val sendMutex = Mutex()
    private val patience = StepPatience(config.gattOperationTimeoutMs, config.gattQuickWriteMs)
    @Volatile private var pendingWrite: CompletableDeferred<Boolean>? = null
    private val helloReceived = CompletableDeferred<ByteArray>()
    protected val openedAtNs: Long = clock.monotonicNs()

    @Volatile final override var heardAtMs = 0L
        private set

    /** When this link turned READY (this phone's monotonic clock); 0 before that. */
    @Volatile var readyAtNs: Long = 0L
        private set

    /**
     * All GATT connections between two phones share one LE connection. A link dropped as
     * a duplicate must therefore end its session without tearing that connection down,
     * or the link being kept dies with it (observed on Android 16).
     */
    open fun closeKeepingConnection() {
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return
        mark("link_closed_keeping_connection")
        keepConnectionOnRelease = true
        mutableState.value = PeerLink.State.CLOSED
        shutdown()
    }

    @Volatile protected var keepConnectionOnRelease = false

    /** It broke, or stopped working. Nobody meant to end it. */
    @Volatile internal var broke = false
        private set

    /** Starts one GATT write/indication. Returns false when Android refused to start it. */
    protected abstract fun startFragmentWrite(fragment: ByteArray): Boolean

    /** Releases the Android objects. Must be idempotent. */
    protected abstract fun releaseTransport()

    protected fun mark(event: String, extra: Map<String, Any?> = emptyMap()) {
        metrics.record(event, mapOf("link" to linkId, "role" to role.name, "since_open_ns" to clock.monotonicNs() - openedAtNs) + extra)
    }

    /** Called by the subclass once the byte pipe is usable (client: CCCD written; server: CCCD enabled). */
    protected suspend fun completeHelloAndBecomeReady() {
        // Only the GATT client knows the negotiated MTU for certain; it tells the server.
        writeFrameRaw(LinkFrame.hello(localShortId, if (role == LinkRole.INITIATOR) attMtu else null).encode())
        val peerId = try {
            withTimeout(config.helloTimeoutMs) { helloReceived.await() }
        } catch (e: TimeoutCancellationException) {
            throw LinkClosedException("no HELLO from peer", e)
        }
        peerShortId = peerId
        readyAtNs = clock.monotonicNs()
        mutableState.value = PeerLink.State.READY
        mark("link_ready", mapOf("mtu" to attMtu, "peer" to peerId.toHex().take(8)))
    }

    final override suspend fun send(frame: ByteArray) {
        if (state != PeerLink.State.READY) throw LinkClosedException("link $linkId is $state")
        writeFrameRaw(frame)
    }

    private suspend fun writeFrameRaw(frame: ByteArray) = sendMutex.withLock {
        val fragments = FragmentCodec.fragment(frame, connectionSessionId, nextFrameId++ and 0xFFFF, GattProfile.fragmentBudget(attMtu), config)
        val started = clock.monotonicNs()
        for (fragment in fragments) writeOneFragment(fragment)
        metrics.record(
            "frame_tx",
            mapOf(
                "link" to linkId, "type" to (frame[0].toInt() and 0xFF), "bytes" to frame.size, "fragments" to fragments.size,
                "fragment_bytes" to fragments.sumOf { it.size }, "mtu" to attMtu, "write_ns" to clock.monotonicNs() - started,
            ),
        )
    }

    private suspend fun writeOneFragment(fragment: ByteArray) {
        var attempt = 0
        var refusedMs = 0L
        while (true) {
            if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) throw LinkClosedException("link closed mid-frame")
            val completion = CompletableDeferred<Boolean>()
            pendingWrite = completion
            val started = try {
                startFragmentWrite(fragment)
            } catch (e: RuntimeException) {
                // A frame that is only partly on air would desynchronise Noise nonces: close instead.
                pendingWrite = null
                failAndClose("GATT write threw ${e.javaClass.simpleName}: ${e.message}")
                throw LinkClosedException("GATT write threw", e)
            }
            if (!started) {
                pendingWrite = null
                // Android returns false/busy when an operation is still settling; back off briefly.
                if (refusedMs >= config.gattBusyMs) {
                    failAndClose("GATT refused to start a write")
                    throw LinkClosedException("GATT write could not start")
                }
                val pause = (refusedMs / 4).coerceIn(15, 250)
                refusedMs += pause
                kotlinx.coroutines.delay(pause)
                continue
            }
            val startedMs = clock.elapsedMs()
            val limitMs = patience.limitMs(isNew = greeting, longRange = phy == LinkPhy.LONG)
            val ok = try {
                withTimeout(limitMs) { completion.await() }
            } catch (e: TimeoutCancellationException) {
                // Not this limit but the shorter one of a goodbye.
                if (clock.elapsedMs() - startedMs < limitMs) throw e
                failAndClose("GATT write timed out")
                throw LinkClosedException("GATT write timeout", e)
            } finally {
                pendingWrite = null
            }
            if (ok) return patience.onDone(clock.elapsedMs() - startedMs)
            if (++attempt > 2) {
                failAndClose("GATT write failed")
                throw LinkClosedException("GATT write failed")
            }
        }
    }

    /** Android callback thread: the outstanding write/indication finished. */
    protected fun onFragmentWriteComplete(success: Boolean) {
        pendingWrite?.complete(success)
    }

    /** Android callback thread: raw fragment bytes arrived from the peer. */
    protected fun onFragmentReceived(bytes: ByteArray) {
        // The spare one of two connections to a phone still gets everything that is meant for the other one.
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return noteLatePieces(latePieces.onPiece(clock.elapsedMs()))
        heardAtMs = clock.elapsedMs()
        val result = synchronized(reassembler) { reassembler.accept(bytes, clock.elapsedMs()) }
        onPieceReceived(bytes.size, complete = result !is FragmentReassembler.Result.Pending)
        when (result) {
            is FragmentReassembler.Result.Complete -> onFrame(result.frame)
            is FragmentReassembler.Result.Rejected -> mark("fragment_rejected", mapOf("cause" to result.reason))
            else -> Unit
        }
    }

    private val latePieces = LatePieces(PlanConfig.DEFAULT)

    private fun noteLatePieces(count: Int?) {
        if (count != null) mark("late_pieces", mapOf("fragments" to count))
    }

    /** The Android object of an ended link is let go: nothing more will arrive on it. */
    protected fun onLetGo() = noteLatePieces(latePieces.atEnd())

    private fun onFrame(frame: ByteArray) {
        val isHello = frame.isNotEmpty() && frame[0].toInt() == LinkFrameType.HELLO.wire
        if (isHello) {
            try {
                val hello = LinkFrame.parseHello(LinkFrame.decode(frame))
                hello.attMtu?.let { hinted ->
                    if (role == LinkRole.RESPONDER && hinted > attMtu) {
                        attMtu = hinted.coerceAtMost(MAX_ATT_MTU)
                        mark("mtu_from_hello", mapOf("mtu" to attMtu))
                    }
                }
                if (!helloReceived.complete(hello.shortId)) mark("hello_duplicate")
            } catch (e: MalformedInputException) {
                mark("hello_malformed", mapOf("cause" to e.message))
            }
            return
        }
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return
        if (frame.size == 1 && frame[0].toInt() == LinkFrameType.BYE.wire) return onTransportDisconnected("the other phone ended it", broke = false)
        // Frames arriving just before this side turns READY (the peer finished HELLO first)
        // are queued, not dropped: the next frame is usually Noise message 1.
        metrics.record("frame_rx", mapOf("link" to linkId, "type" to (frame[0].toInt() and 0xFF), "bytes" to frame.size))
        if (inbound.trySend(frame).isFailure) {
            // The upper layer is not keeping up; dropping would desynchronise Noise, so close.
            failAndClose("inbound frame queue overflow")
        }
    }

    final override fun incomingFrames(): Flow<ByteArray> = inbound.receiveAsFlow()

    protected fun failAndClose(reason: String) {
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return
        mark("link_failed", mapOf("cause" to reason))
        broke = true
        mutableState.value = PeerLink.State.FAILED
        shutdown()
    }

    /** Called by subclasses when Android reports the connection is gone. */
    protected fun onTransportDisconnected(reason: String, broke: Boolean = true) {
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return
        this.broke = broke
        mark("link_disconnected", mapOf("cause" to reason))
        mutableState.value = PeerLink.State.CLOSED
        shutdown()
    }

    private fun shutdown() {
        pendingWrite?.complete(false)
        helloReceived.completeExceptionally(LinkClosedException("link closed"))
        inbound.close()
        synchronized(reassembler) { reassembler.clear() }
        releaseTransport()
    }

    /**
     * Ends the connection and tells the other phone. Without that it may not notice: when it still holds
     * a second GATT client to this phone, Android keeps the Bluetooth connection up.
     */
    suspend fun closeAndTell() {
        if (state == PeerLink.State.READY) {
            runCatching { withTimeout(if (phy == LinkPhy.LONG) LONG_RANGE_BYE_MS else BYE_MS) { writeFrameRaw(LinkFrame(LinkFrameType.BYE, ByteArray(0)).encode()) } }
        }
        close()
    }

    final override suspend fun endUnanswered() {
        broke = true
        closeAndTell()
    }

    final override suspend fun close() {
        if (state == PeerLink.State.CLOSED || state == PeerLink.State.FAILED) return
        mutableState.value = PeerLink.State.CLOSING
        mark("link_close_requested")
        mutableState.value = PeerLink.State.CLOSED
        shutdown()
    }

    companion object {
        /** Largest ATT MTU the BLE spec allows; bounds a peer's HELLO hint. */
        const val MAX_ATT_MTU = 517
        private const val BYE_MS = 500L
        private const val LONG_RANGE_BYE_MS = 2_000L
        /** BluetoothDevice.PHY_LE_CODED */
        private const val PHY_CODED = 3
    }

    /** Periodic reassembly timeout sweep, driven by the link manager. */
    fun sweepReassembly() {
        val dropped = synchronized(reassembler) { reassembler.sweep(clock.elapsedMs()) }
        if (dropped > 0) mark("reassembly_timeout", mapOf("frames" to dropped))
    }
}
