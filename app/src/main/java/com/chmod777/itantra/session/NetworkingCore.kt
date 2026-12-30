package com.chmod777.itantra.session

import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.dtn.DtnEncounter
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.ProbeEchoFrame
import com.chmod777.itantra.protocol.ProbeFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.rules.LinkHealth
import com.chmod777.itantra.rules.LinkPhy
import com.chmod777.itantra.transport.LinkClosedException
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.PeerLink
import com.chmod777.itantra.transport.SlidingWindowLimiter
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

fun interface FrameSink {
    suspend fun sendFrame(frame: ProtocolFrame)
}

/** What upper layers may know about a live secure session. No MAC, no device name. */
interface SessionHandle : FrameSink {
    val peerSessionKey: String
    val linkId: String
    val transportKind: TransportKind
    val peerShortIdHex: String
    /** Which device this is, as far as the radio knows. Only for counting. */
    val sourceKey: String get() = peerSessionKey
    val capabilities: PeerCapabilities
    val handshakeHash: ByteArray
    val openedAtNs: Long
    val negotiatedMtu: Int?
    /** How this connection sends now, as the radio reports it. */
    val phy: LinkPhy get() = LinkPhy.UNKNOWN
    /** Which of the two phones made the connection. Each side can say it of itself, and neither can say both. */
    val weCalled: Boolean
    suspend fun close()
}

/** The short ID in this phone's Bluetooth signal, also while the connection has a name of its own. */
val SessionHandle.signalIdHex: String get() = peerShortIdHex.substringBefore('~')

/** A protocol feature layered on sessions (SOS, benchmark probes). */
interface SessionFeature {
    val frameTypes: Set<FrameType>
    fun onSessionOpened(handle: SessionHandle) {}
    suspend fun onFrame(handle: SessionHandle, frame: ProtocolFrame)
    fun onSessionClosed(handle: SessionHandle) {}
    /** Someone's help may depend on this connection now, so it is asked more often whether it still works. */
    fun mustWork(handle: SessionHandle): Boolean = false
}

data class SessionInfo(
    val peerSessionKey: String,
    val linkId: String,
    val transportKind: TransportKind,
    val peerShortIdHex: String,
    val relaysBundles: Boolean,
    val availableToHelp: Boolean,
    val handshakeMs: Double,
    val negotiatedMtu: Int?,
)

/**
 * Hop-secure session orchestration (spec §3, §9, §49): READY PeerLink → Noise XX
 * → strict frame decode → DTN encounter / SOS / probes. Pure Kotlin; the Android
 * service only supplies links, the clock and the metrics sink.
 */
class NetworkingCore(
    private val scope: CoroutineScope,
    private val dtn: DtnNode,
    private val config: ProtocolConfig,
    private val clock: DtnClock,
    private val metrics: MetricsSink,
    private val features: List<SessionFeature>,
    /** This phone's key towards its neighbours. It says nothing about who the user is. */
    private val staticKey: NoiseStaticKey,
    capabilities: PeerCapabilities,
    /** By session key: false while a pass is required and that phone has not shown one. An SOS never needs it. */
    private val mayTalk: (String) -> Boolean = { true },
) {
    @Volatile var localCapabilities: PeerCapabilities = capabilities
    private val handshakeLimiter = SlidingWindowLimiter(60_000, config.noiseHandshakesPerPeerPerMinute)
    private data class Running(val handle: SessionHandle, val encounter: DtnEncounter, val link: PeerLink)
    private val encounters = ConcurrentHashMap<String, Running>()
    private val roundRequests = ConcurrentHashMap<String, Channel<Unit>>()
    private val mutableSessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = mutableSessions

    /** The user is in a live session: what is said should leave at once. */
    @Volatile var inLiveSession = false
    private fun roundEveryMs() = if (inLiveSession) config.liveRoundIntervalMs else config.minInventoryRoundIntervalMs

    private var storeWatcher: Job? = null

    fun start() {
        storeWatcher = scope.launch {
            dtn.events.collect { event ->
                when (event) {
                    is DtnEvent.StoreChanged -> roundRequests.values.forEach { it.trySend(Unit) }
                    is DtnEvent.Arrived -> metrics.record("dtn_arrived", mapOf("kind" to if (event.receipt) "receipt" else "message", "through_phones" to event.through))
                    is DtnEvent.HandedOn -> metrics.record("dtn_handed_on", mapOf("times" to event.times))
                    else -> Unit
                }
            }
        }
    }

    fun session(peerSessionKey: String): SessionHandle? = encounters[peerSessionKey]?.handle
    fun sessionHandles(): List<SessionHandle> = encounters.values.map { it.handle }

    /** Takes ownership of a READY link. Returns immediately; the session runs in [scope]. */
    fun attach(link: PeerLink): Job = scope.launch {
        val linkFields = mapOf("link" to link.linkId, "transport" to link.transportKind.label, "role" to link.role.name)
        if (!handshakeLimiter.tryAcquire(link.sourceKey, clock.elapsedMs())) {
            metrics.record("noise_rate_limited", linkFields)
            link.close()
            return@launch
        }
        metrics.record("noise_start", linkFields)
        val said = localCapabilities
        val secure = try {
            SecureSession.establish(link, this, staticKey, said, config, clock::monotonicNs)
        } catch (e: HandshakeFailedException) {
            metrics.record("noise_failed", linkFields + ("cause" to e.message))
            link.close()
            return@launch
        }
        link.greeted()
        link.onLongRangeAgreed(said.longRange && secure.peerCapabilities.longRange)
        metrics.record("noise_done", linkFields + ("handshake_ns" to secure.handshakeDurationNs))
        runSession(secure)
    }

    private suspend fun runSession(secure: SecureSession) = coroutineScope {
        val health = LinkHealth(config, clock.elapsedMs())
        var heardAtMs = clock.elapsedMs()
        // Only an answer to the newest question counts, so that a late one cannot cover for what was sent since.
        var question: ByteArray? = null
        val handle = object : SessionHandle {
            override val peerSessionKey = secure.peerSessionKey
            override val linkId = secure.link.linkId
            override val transportKind = secure.link.transportKind
            override val peerShortIdHex get() = secure.link.peerName
            override val sourceKey get() = secure.link.sourceKey
            override val capabilities = secure.peerCapabilities
            override val handshakeHash get() = secure.handshakeHash
            override val openedAtNs = clock.monotonicNs()
            override val negotiatedMtu get() = secure.link.negotiatedMtu
            override val phy get() = secure.link.phy
            override val weCalled get() = secure.link.role == LinkRole.INITIATOR
            override suspend fun sendFrame(frame: ProtocolFrame) {
                if (!frame.type.isRegular) secure.link.hurry(sos = frame.type.isSos)
                secure.send(frame.encode())
                if (frame.type.matters) health.onSent(urgent = frame.type.isSos)
            }
            override suspend fun close() = secure.close()
        }
        val encounter = DtnEncounter(dtn, handle, handle.peerSessionKey, config, clock, metrics)
        // The same phone on a new connection: keep the newest, and end what hung on the old one before the new one starts.
        encounters[handle.peerSessionKey]?.let { old ->
            if (!secure.link.replaces(old.link)) {
                secure.close()
                return@coroutineScope
            }
            encounters.remove(handle.peerSessionKey)
            features.forEach { it.onSessionClosed(old.handle) }
            old.handle.close()
        }
        encounters[handle.peerSessionKey] = Running(handle, encounter, secure.link)
        val rounds = Channel<Unit>(Channel.CONFLATED).also { roundRequests[handle.peerSessionKey] = it }
        publishSessions(handle.peerSessionKey, secure.handshakeDurationNs)
        features.forEach { it.onSessionOpened(handle) }

        val roundLoop = launch {
            try {
                encounter.startRound(force = true)
                while (true) {
                    // A store change or the periodic anti-entropy timer, whichever comes first.
                    val changed = withTimeoutOrNull(config.periodicInventoryRoundMs) { rounds.receive() } != null
                    if (changed) secure.link.hurry(sos = false)
                    while (!encounter.startRound(everyMs = roundEveryMs())) delay(roundEveryMs())
                }
            } catch (e: LinkClosedException) {
                // The link died under us: end this session cleanly so a new one can form.
                metrics.record("round_send_failed", mapOf("link" to handle.linkId, "cause" to e.message))
                secure.close()
            }
        }
        val handingOver = launch {
            try {
                encounter.serve()
            } catch (e: LinkClosedException) {
                metrics.record("bundle_send_failed", mapOf("link" to handle.linkId, "cause" to e.message))
                secure.close()
            }
        }
        val checking = launch {
            try {
                while (true) {
                    delay(config.linkTickMs)
                    val now = clock.elapsedMs()
                    val mustWork = features.any { it.mustWork(handle) }
                    if (mustWork) secure.link.hurry(sos = true)
                    when (health.tick(now, maxOf(heardAtMs, secure.link.heardAtMs), mustWork)) {
                        LinkHealth.Step.NOTHING -> Unit
                        LinkHealth.Step.ASK -> {
                            val id = Primitives.randomBytes(ProbeFrame.PROBE_ID_BYTES)
                            question = id
                            health.onAsking()
                            metrics.record("link_check", mapOf("link" to handle.linkId, "question" to health.asked, "heard_ago_ms" to now - maxOf(heardAtMs, secure.link.heardAtMs)))
                            secure.send(ProbeFrame(id, hopsRemaining = 0, hopsTraversed = 0, echoPayload = false, payload = ByteArray(0)).encode())
                            clock.elapsedMs().let { health.onAsked(it, it - now, longRange = secure.link.phy == LinkPhy.LONG) }
                        }
                        LinkHealth.Step.END -> {
                            metrics.record("link_silent", mapOf("link" to handle.linkId, "questions" to health.asked, "heard_ago_ms" to now - maxOf(heardAtMs, secure.link.heardAtMs)))
                            secure.endUnanswered()
                            return@launch
                        }
                    }
                }
            } catch (e: LinkClosedException) {
                secure.close()
            }
        }
        suspend fun handleFrame(frame: ProtocolFrame) {
            if (frame is ProbeEchoFrame && question?.contentEquals(frame.probeId) == true) {
                question = null
                health.onAnswer()
                return
            }
            if (frame.type.wire < FrameType.SOS_OFFER.wire) {
                if (!encounter.handle(frame)) throw SessionTerminatedException("peer exceeded DTN limits")
            } else {
                features.firstOrNull { frame.type in it.frameTypes }?.onFrame(handle, frame)
            }
        }
        // Frames that came before the pass did. The other phone will not send them again soon.
        val early = ArrayDeque<ProtocolFrame>()
        suspend fun handleEarly() {
            while (early.isNotEmpty() && mayTalk(handle.peerSessionKey)) handleFrame(early.removeFirst())
        }
        var strikes = 0
        try {
            secure.incoming().collect { bytes ->
                heardAtMs = clock.elapsedMs()
                val frame = try {
                    ProtocolFrame.decode(bytes, config)
                } catch (e: MalformedInputException) {
                    metrics.record("frame_malformed", mapOf("link" to handle.linkId, "cause" to e.message))
                    if (++strikes >= config.maxMalformedFramesPerSession) throw SessionTerminatedException("too many malformed frames")
                    return@collect
                }
                if (frame.type.isSos) secure.link.hurry(sos = true)
                handleEarly()
                if (frame.needsPass && !mayTalk(handle.peerSessionKey)) {
                    // A bundle is only ever sent when this phone asked for it, and it asks nothing yet.
                    if (frame.type != FrameType.BUNDLE && early.size < MAX_EARLY) early.addLast(frame)
                    return@collect
                }
                handleFrame(frame)
                handleEarly()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            metrics.record("session_closed", mapOf("link" to handle.linkId, "cause" to (e.message ?: e.javaClass.simpleName)))
        } finally {
            // The channel is not closed: the loop may be just about to wait on it.
            roundLoop.cancel()
            handingOver.cancel()
            checking.cancel()
            if (encounters[handle.peerSessionKey]?.handle === handle) {
                encounters.remove(handle.peerSessionKey)
                roundRequests.remove(handle.peerSessionKey)
                handshakeNs.remove(handle.peerSessionKey)
            }
            features.forEach { it.onSessionClosed(handle) }
            publishSessions(null, 0)
            secure.close()
        }
    }

    private val handshakeNs = ConcurrentHashMap<String, Long>()

    private fun publishSessions(newKey: String?, newHandshakeNs: Long) {
        if (newKey != null) handshakeNs[newKey] = newHandshakeNs
        mutableSessions.value = encounters.values.map { (handle, _) ->
            SessionInfo(
                peerSessionKey = handle.peerSessionKey,
                linkId = handle.linkId,
                transportKind = handle.transportKind,
                peerShortIdHex = handle.peerShortIdHex,
                relaysBundles = handle.capabilities.relaysBundles,
                availableToHelp = handle.capabilities.availableToHelp,
                handshakeMs = (handshakeNs[handle.peerSessionKey] ?: 0) / 1e6,
                negotiatedMtu = handle.negotiatedMtu,
            )
        }
    }

    fun stop() {
        storeWatcher?.cancel()
        encounters.values.forEach { (handle, _) -> scope.launch { handle.close() } }
    }

    private companion object {
        const val MAX_EARLY = 40
        val FrameType.isSos get() = name.startsWith("SOS_")
        /** Everything but an SOS, the pass itself, and the question whether this connection still works. */
        val ProtocolFrame.needsPass get() = type != FrameType.APP_PASS && !type.isSos && type != FrameType.PROBE_ECHO && !(this is ProbeFrame && hopsRemaining == 0)
        /** These come by themselves all the time, so they do not make a connection fast. */
        val FrameType.isRegular get() = this == FrameType.INVENTORY || this == FrameType.INVENTORY_END || this == FrameType.PROBE_ECHO
        /** Not worth a question of their own: an empty list is sent every half minute, and a probe is itself one. */
        val FrameType.matters get() = this != FrameType.INVENTORY_END && this != FrameType.PROBE && this != FrameType.PROBE_ECHO
    }
}
