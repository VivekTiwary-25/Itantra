package com.chmod777.itantra.transport.ble

import android.content.Context
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.ConnectPauses
import com.chmod777.itantra.rules.LinkRoom
import com.chmod777.itantra.rules.LinkSlot
import com.chmod777.itantra.rules.LinkSlots
import com.chmod777.itantra.rules.LinkPhy
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.rules.LongRangeTrouble
import com.chmod777.itantra.rules.Pace
import com.chmod777.itantra.rules.TwoSignals
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.session.SessionFaultInjection
import com.chmod777.itantra.rules.RadioPace
import com.chmod777.itantra.rules.RetryPauses
import com.chmod777.itantra.rules.SilentCallers
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.rules.searchIsQuiet
import com.chmod777.itantra.sos.NearbyPhone
import com.chmod777.itantra.sos.SosSignal
import com.chmod777.itantra.transport.ConnectionRolePolicy
import com.chmod777.itantra.transport.LinkClosedException
import com.chmod777.itantra.transport.PeerLink
import com.chmod777.itantra.transport.ScanRestartLimiter
import com.chmod777.itantra.transport.SlidingWindowLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** UI/metrics-safe view of a nearby phone: rotating short ID and signal only, never a MAC. */
data class ObservedPeer(
    val shortIdHex: String,
    val rssi: Int,
    val sosActive: Boolean,
    val receiving: SosReceiving,
    val lastSeenAgoMs: Long,
    val linked: Boolean,
)

data class DiscoveryStatus(
    val advertising: String,
    val scanning: Boolean,
    val scanError: String?,
    val gattServer: Boolean,
    val localShortIdHex: String,
    val links: Int,
)

/**
 * BLE PeerLink manager (spec §4, §6, §8): advertise + scan + GATT server +
 * deterministic client connections. Hands READY links to [onLinkReady]; nothing
 * above this class sees Android Bluetooth objects or addresses.
 */
class BleLinkManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val config: ProtocolConfig,
    private val clock: DtnClock,
    private val metrics: MetricsSink,
    private val plan: PlanConfig = PlanConfig.DEFAULT,
    private val onLinkReady: (PeerLink) -> Unit,
) {
    private class Observation(
        @Volatile var hit: ScanHit,
        val firstSeenMs: Long,
        @Volatile var lastSeenMs: Long,
        val signals: TwoSignals,
        val samples: ArrayDeque<Int> = ArrayDeque(),
    )

    private val policy = ConnectionRolePolicy(config)
    private val scanLimiter = ScanRestartLimiter(config)
    private val attemptLimiter = SlidingWindowLimiter(60_000, config.connectAttemptsPerPeerPerMinute)
    private val observations = ConcurrentHashMap<String, Observation>()
    private val links = ConcurrentHashMap<String, BleGattLinkCore>()
    private val linkedAddresses = ConcurrentHashMap<BleGattLinkCore, String>()
    private val ending: MutableSet<BleGattLinkCore> = ConcurrentHashMap.newKeySet()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    /** Device addresses with a client attempt in flight: one GATT client per peer device, ever. */
    private val connectingAddresses = ConcurrentHashMap.newKeySet<String>()
    private val slots = LinkSlots(plan)
    private val room = LinkRoom(plan)
    private val pauses = ConnectPauses(plan)
    private val silentCallers = SilentCallers(plan)
    @Volatile private var doorOpen = true
    @Volatile private var wanted: Set<String> = emptySet()
    @Volatile private var kept: Set<String> = emptySet()
    /** Peers this phone connected to because of an SOS. */
    private val sosLinks = ConcurrentHashMap.newKeySet<String>()
    /** When a peer was last connected, so that in a crowd everyone gets a turn. */
    private val lastVisitMs = ConcurrentHashMap<String, Long>()
    /** Phones whose last connection ended before they said who they are. */
    private val neverAnswered = ConcurrentHashMap<String, Long>()

    /** This phone's own short ID as it is in the air now. It changes from time to time. */
    val shortId: ByteArray get() = localShortId

    @Volatile private var localShortId = Primitives.randomBytes(LinkFrame.SHORT_ID_BYTES)
    @Volatile private var lastRotationMs = clock.elapsedMs()
    @Volatile private var receiving = SosReceiving.NORMAL
    @Volatile private var signal = SosSignal.NONE
    @Volatile private var helping = false
    /** There is something to deliver, or the user is looking at the app. */
    @Volatile var busy = false
    @Volatile private var pace = RadioPace(Pace.MEDIUM, Pace.MEDIUM)
    @Volatile private var advertised: AdvertisementPayload? = null

    private val advertiser = BleAdvertiser(context, metrics)
    private val scanner = BleScanner(context, metrics)
    private val longAdvertiser = LongRangeAdvertiser(context, metrics)
    private val longScanner = LongRangeScanner(context, metrics)
    private val longTrouble = LongRangeTrouble(plan)
    /** The switch is on, and this phone can do it. Everything below that is about long range waits for this. */
    @Volatile private var longRange = false
    @Volatile private var longScanTriedMs: Long? = null
    @Volatile private var longSignalTriedMs = 0L
    @Volatile private var highPower = false
    private val server = BleGattServer(context, scope, config, clock, metrics, { localShortId }) { link ->
        register(link, link.deviceAddress)
    }
    private var tickJob: Job? = null
    @Volatile private var serverUp = false
    /** Android allows few scan starts, so one that came too soon is made up for later. */
    @Volatile private var scanDue = false
    @Volatile private var scanStartedMs = clock.elapsedMs()
    /** When any phone was last heard by the normal search, and by the one on long range. */
    @Volatile private var normalHeardMs: Long? = null
    @Volatile private var longHeardMs: Long? = null

    private val signalPauses = RetryPauses(plan.startPausesMs)
    private val serverPauses = RetryPauses(plan.startPausesMs)
    /** Held while signalling or listening is started, so that two starts never mix and none comes after [stop]. */
    private val starting = Any()
    private var stopped = false

    private val mutablePeers = MutableStateFlow<List<ObservedPeer>>(emptyList())
    val peers: StateFlow<List<ObservedPeer>> = mutablePeers
    private val mutableStatus = MutableStateFlow(DiscoveryStatus("stopped", false, null, false, "", 0))
    val status: StateFlow<DiscoveryStatus> = mutableStatus

    suspend fun start() {
        openServer()
        startAdvertising()
        startScan()
        tickJob = scope.launch {
            var lastTrouble: String? = null
            while (isActive) {
                // Everything here hangs on this one loop, so a bad round must not end it.
                try {
                    tick()
                    lastTrouble = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val trouble = e.javaClass.simpleName
                    if (trouble != lastTrouble) metrics.record("tick_failed", mapOf("cause" to trouble))
                    lastTrouble = trouble
                }
                delay(1_000)
            }
        }
    }

    private suspend fun openServer() {
        serverUp = server.start()
        if (serverUp) return serverPauses.worked()
        metrics.record("gatt_server_failed", emptyMap())
        serverPauses.failed(clock.elapsedMs())
    }

    /** Others can only connect to this phone while its server is open. Opening takes a while, so it has a job of its own. */
    private fun keepServer(now: Long) {
        if (serverUp || !serverPauses.begin(now)) return
        scope.launch {
            try {
                openServer()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                metrics.record("gatt_server_failed", mapOf("cause" to e.javaClass.simpleName))
                serverPauses.failed(clock.elapsedMs())
            }
        }
    }

    /** Only the normal signal. The one on long range is looked after in [keepLongRange]. */
    private fun keepSignal(now: Long) {
        if (advertiser.status is BleAdvertiser.Status.Failed && signalPauses.begin(now)) startAdvertising()
    }

    fun stop() {
        synchronized(starting) { stopped = true }
        signalPauses.stop()
        serverPauses.stop()
        tickJob?.cancel()
        scanner.stop()
        advertiser.stop()
        longScanner.stop()
        longAdvertiser.stop()
        links.values.forEach { link -> scope.launch { link.close() } }
        links.clear()
        linkedAddresses.clear()
        server.stop()
        BleGattClientLink.closeAllLingering()
        publishStatus()
    }

    /** What this phone tells everyone in range. Takes effect at once. */
    fun setSignal(signal: SosSignal, receiving: SosReceiving, helping: Boolean) {
        this.signal = signal
        this.receiving = receiving
        this.helping = helping
        refreshRadio()
    }

    /**
     * The normal signal, the normal listening and every connection that is needed for an SOS stay as they are.
     * The other connections are made anew when it is switched on, because the phones agree on it when they greet.
     */
    fun setLongRange(on: Boolean) {
        val can = on && longRangeSupport(context) == LongRangeSupport.YES
        if (can == longRange) return
        longRange = can
        if (can) {
            longScanTriedMs = null
            startLongSignal()
            // Also those that had it once: the other phone does not hear of this switch in any other way.
            links.filter { (id, link) -> id !in kept && id !in sosLinks && link.longRangeAgreed != null && link.phy != LinkPhy.LONG }.keys.forEach { drop(it, "long range was switched on") }
        } else {
            longAdvertiser.stop()
            longScanner.stop()
        }
    }

    /** How far away this phone can be found. A connection that is open already does not get stronger by it. */
    fun setHighPower(on: Boolean) {
        if (on == highPower) return
        highPower = on
        if (advertised != null) startAdvertising()
    }

    fun setNeeds(connectTo: Set<String>, keep: Set<String>) {
        wanted = connectTo
        kept = keep
    }

    /** Phones heard lately. Every field is a hint from the signal, which anyone could fake. */
    fun nearby(): List<NearbyPhone> {
        val now = clock.elapsedMs()
        return observations.filter { (_, o) -> now - o.lastSeenMs < config.peerStaleMs }.map { (id, o) ->
            val samples = synchronized(o.samples) { o.samples.sorted() }
            NearbyPhone(
                shortIdHex = id,
                signalDbm = if (samples.size >= MIN_SAMPLES) samples[samples.size / 2] else null,
                receiving = o.hit.payload.receiving,
                sosOpen = o.hit.payload.sosActive,
                help = o.hit.payload.help,
                silentAtMs = neverAnswered[id],
            )
        }
    }

    /** What its signal was like when it was last heard. */
    fun heard(shortIdHex: String): ObservedPeer? = observations[shortIdHex]?.let { seen(shortIdHex, it, clock.elapsedMs()) }

    private fun payload() = AdvertisementPayload.of(localShortId, receiving, signal.open, signal.help, clock.elapsedMs() - signal.startedAtMs)

    /** Restarts signalling or listening only when what they should do has changed. */
    private fun refreshRadio() {
        val now = clock.elapsedMs()
        val heard = observations.values.count { now - it.lastSeenMs < config.peerStaleMs }
        val next = RadioPace.of(signal.open, helping, receiving == SosReceiving.FIRST_RESPONDER, heard, busy, plan)
        val before = pace
        pace = next
        val doorBefore = doorOpen
        doorOpen = silentCallers.doorOpen(signal.open && connecting.any { it in sosLinks }, now)
        if (doorOpen != doorBefore) metrics.record("door", mapOf("open" to doorOpen))
        if (next.signal != before.signal || payload() != advertised || doorOpen != doorBefore) startAdvertising()
        // An SOS must not wait because a quiet search was started again just now.
        if (next.listen != before.listen) startScan(urgent = next.listen == Pace.FAST)
    }

    private fun startAdvertising() {
        synchronized(starting) {
            if (stopped) return
            val payload = payload()
            advertised = payload
            // A phone has room for only a few signals. The normal one always gets its place first.
            longAdvertiser.stop()
            advertiser.start(payload, pace.signal, doorOpen, highPower, ::onSignalStatus)
        }
    }

    private fun onSignalStatus(status: BleAdvertiser.Status) {
        if (status == BleAdvertiser.Status.Advertising) signalPauses.worked()
        if (status is BleAdvertiser.Status.Failed) signalPauses.failed(clock.elapsedMs(), status.forGood)
        if (longRange && status == BleAdvertiser.Status.Advertising) startLongSignal()
        publishStatus()
    }

    private fun startLongSignal() {
        synchronized(starting) {
            val payload = advertised ?: return
            if (stopped || !longRange || advertiser.status != BleAdvertiser.Status.Advertising) return
            longSignalTriedMs = clock.elapsedMs()
            longAdvertiser.start(payload, pace.signal, doorOpen, highPower)
        }
    }

    /** Once, and again after a failure. Android allows an app few scan starts, and the normal one goes first. */
    private fun keepLongRange(now: Long) {
        if (!longRange) return
        if (!longAdvertiser.running && now - longSignalTriedMs >= LONG_AGAIN_MS) startLongSignal()
        val quiet = longScanner.scanning && searchIsQuiet(now, longScanTriedMs ?: now, longHeardMs, plan)
        if (longScanner.scanning && !quiet || !scanner.scanning || scanDue || longScanTriedMs?.let { now - it < LONG_AGAIN_MS } == true) return
        synchronized(starting) {
            if (stopped || !scanLimiter.tryAcquire(now)) return
            if (quiet) metrics.record("scan_quiet", mapOf("how" to "long range", "heard_ago_ms" to longHeardMs?.let { now - it }))
            longScanTriedMs = now
            longScanner.start(::onHit)
        }
    }

    /** The old search goes on until the new one may start, and then one follows the other at once: an SOS needs it all the time. */
    private fun restartQuietScan(now: Long) {
        if (!searchIsQuiet(now, scanStartedMs, normalHeardMs, plan)) return
        metrics.record("scan_quiet", mapOf("how" to "normal", "heard_ago_ms" to normalHeardMs?.let { now - it }))
        startScan()
    }

    private fun startScan(urgent: Boolean = false) {
        synchronized(starting) {
            if (stopped) return
            val now = clock.elapsedMs()
            if (!scanLimiter.tryAcquire(now, urgent)) {
                metrics.record("scan_start_deferred", emptyMap())
                scanDue = true
                return
            }
            scanDue = false
            scanStartedMs = now
            scanner.start(pace.listen, onHit = ::onHit, onFailure = { publishStatus() })
        }
        publishStatus()
    }

    private fun onHit(hit: ScanHit) {
        if (hit.coded) longHeardMs = clock.elapsedMs() else normalHeardMs = clock.elapsedMs()
        val id = hit.payload.shortId.toHex()
        if (hit.payload.shortId.contentEquals(localShortId) || id in SessionFaultInjection.outOfRange) return
        val now = clock.elapsedMs()
        val observation = observations.compute(id) { _, existing ->
            val o = existing ?: Observation(hit, now, now, TwoSignals(plan)).also {
                metrics.record("peer_discovered", mapOf("peer" to id.take(8), "rssi" to hit.rssi))
            }
            o.signals.onHeard(hit.coded, now)
            // The long range signal comes from an address of its own. While the normal one is heard, that is the one to call.
            o.hit = if (hit.coded && o.signals.normalFresh(now)) ScanHit(o.hit.device, hit.payload, o.hit.rssi) else hit
            o.lastSeenMs = now
            o
        }!!
        if (hit.coded && observation.signals.normalFresh(now)) return
        synchronized(observation.samples) {
            observation.samples.addLast(hit.rssi)
            while (observation.samples.size > 8) observation.samples.removeFirst()
        }
    }

    private fun tick() {
        val now = clock.elapsedMs()
        observations.entries.removeIf { now - it.value.lastSeenMs > config.peerStaleMs * 4 }
        if (lastVisitMs.size > MAX_VISITS) lastVisitMs.entries.removeIf { now - it.value > REVISIT_MS }
        if (neverAnswered.size > MAX_VISITS) neverAnswered.keys.retainAll(lastVisitMs.keys)
        server.sweep()
        links.values.forEach { it.sweepReassembly() }
        if (!scanner.scanning || scanDue) startScan(urgent = scanDue && pace.listen == Pace.FAST) else restartQuietScan(now)
        refreshRadio()
        keepSignal(now)
        keepServer(now)
        keepLongRange(now)
        links.values.forEach { it.tickLongRange(longRange, longTrouble.mayAsk(it.peerSessionId.toHex(), now)) }
        links.forEach { (id, link) -> link.tickPace(sos = signal.open || helping, live = id in kept) }
        maybeRotateShortId(now)
        val heard = observations.entries.filter { now - it.value.lastSeenMs < config.peerStaleMs }
        slots.ownSos = signal.open || helping
        room.around = heard.size
        room.onOpen(links.values.filter { it.state == PeerLink.State.READY }.distinctBy { it.peerSessionId.toHex() }.size)
        slots.places = room.places(now, slots.ownSos)
        val sosNearby = signal.open || helping || heard.any { it.value.hit.payload.sosActive }
        val unlinked = heard.filter { (id, o) -> !isLinkedOrConnecting(id, o.hit.device.address) }
        val waiting = unlinked.any { (id, _) -> now - (lastVisitMs[id] ?: Long.MIN_VALUE / 2) > REVISIT_MS }
        val sosWaiting = unlinked.any { (id, o) -> o.hit.payload.sosActive && now - (lastVisitMs[id] ?: Long.MIN_VALUE / 2) > REVISIT_MS }
        slots.toDrop(openSlots(now), sosNearby, waiting, sosWaiting).forEach { drop(it, "making room") }
        val (forSos, forMessages) = unlinked.partition { it.key in wanted }
        val byId = forSos.associate { it.key to it.value }
        LinkSlots.sosOrder(byId.keys.toList(), neverAnswered.keys, lastVisitMs).forEach { id -> consider(id, byId.getValue(id), now, forSos = true, sosNearby) }
        // Whoever has not been visited for longest comes first.
        forMessages.sortedBy { lastVisitMs[it.key] ?: Long.MIN_VALUE }.forEach { (id, observation) -> consider(id, observation, now, forSos = false, sosNearby) }
        publishPeers(now)
        publishStatus()
    }

    private fun isLinkedOrConnecting(id: String, address: String): Boolean =
        // Also by address: a phone that restarted iTantra has a new short ID, and a second GATT client to
        // the same device makes its server mix up both clients' frames.
        id in connecting || links.containsKey(id) || linkedAddresses.containsValue(address) || address in connectingAddresses

    /** A connection that is being ended is not counted, so it cannot be ended twice for two new ones. */
    private fun openSlots(now: Long): List<LinkSlot> = links.filterValues { it !in ending }.map { (id, link) ->
        val sosPeer = observations[id]?.hit?.payload?.sosActive == true
        val openForMs = now - link.readyAtNs / 1_000_000
        val knownSilent = link.greeting && silentCallers.wasSilent(linkedAddresses[link], now)
        LinkSlot(id, sos = id in sosLinks || id in kept || id in wanted || sosPeer, keep = id in kept, openForMs = if (knownSilent) maxOf(openForMs, plan.helloMs) else openForMs, greeting = link.greeting)
    } + connecting.filter { !links.containsKey(it) }.map { LinkSlot(it, sos = it in sosLinks, keep = true, openForMs = 0) }

    private fun drop(id: String, why: String) {
        val link = links[id] ?: return
        if (!ending.add(link)) return
        metrics.record("link_dropped", mapOf("link" to link.linkId, "why" to why))
        lastVisitMs[id] = clock.elapsedMs()
        scope.launch { link.closeAndTell() }
    }

    private fun consider(id: String, observation: Observation, now: Long, forSos: Boolean, sosNearby: Boolean) {
        val decision = policy.decide(
            localShortId = localShortId,
            peerShortId = observation.hit.payload.shortId,
            firstSeenMs = observation.firstSeenMs,
            nowMs = now,
            alreadyLinked = false,
            activeLinks = 0, // Places are decided below, where SOS and messages differ.
            attemptsInLastMinute = attemptLimiter.count(id, now),
            forSos = forSos,
        )
        if (decision != ConnectionRolePolicy.Decision.INITIATE || !pauses.mayTry(id, now, forSos)) return
        val open = openSlots(now)
        when (val place = if (forSos) slots.forSos(open) else slots.forMessages(open, sosNearby)) {
            LinkSlots.Decision.Wait -> return
            LinkSlots.Decision.Open -> Unit
            is LinkSlots.Decision.OpenAfterDropping -> drop(place.id, "sos")
        }
        if (forSos) sosLinks += id else sosLinks -= id
        connect(id, observation)
    }

    private fun connect(id: String, observation: Observation) {
        if (!attemptLimiter.tryAcquire(id, clock.elapsedMs())) return
        val address = observation.hit.device.address
        if (!connectingAddresses.add(address)) return
        connecting += id
        val byLongRange = longRange && observation.signals.onlyLong(clock.elapsedMs())
        val link = BleGattClientLink(context, observation.hit.device, observation.hit.payload.shortId, localShortId, config, clock, metrics, scope, { atOnce -> onRefused(id, atOnce) }, byLongRange)
        metrics.record("connect_attempt", mapOf("peer" to id.take(8), "link" to link.linkId) + if (byLongRange) mapOf("how" to "long range") else emptyMap())
        scope.launch {
            try {
                link.connect()
                room.onConnected(openSlots(clock.elapsedMs()).count { it.id != id })
                register(link, observation.hit.device.address)
            } catch (e: LinkClosedException) {
                metrics.record("connect_failed", mapOf("peer" to id.take(8), "cause" to e.message))
                pauses.onTrouble(id, clock.elapsedMs())
            } finally {
                connecting -= id
                connectingAddresses -= address
            }
        }
    }

    /** While it goes on trying, a phone that is needed for an SOS already gets the place of another one. */
    private fun onRefused(id: String, atOnce: Boolean): Boolean {
        val now = clock.elapsedMs()
        val open = openSlots(now)
        // A phone that has gone away says nothing about room, and one that is being called may not have any either.
        if (!atOnce && now - (observations[id]?.lastSeenMs ?: 0) > STILL_THERE_MS) return true
        val others = if (atOnce) open.count { it.id != id } else links.count { it.key != id && it.value !in ending }
        val less = room.onRefused(id, others, now)
        slots.places = room.places(now, slots.ownSos)
        metrics.record("connect_refused", mapOf("peer" to id.take(8), "at_once" to atOnce, "others" to others, "places" to slots.places, "less" to less))
        if (!atOnce) return true
        if (id !in sosLinks) return false
        // The place that this one hopes for is not its own yet.
        return when (val place = slots.forSos(open.filter { it.id != id }, minOf(others, slots.places))) {
            LinkSlots.Decision.Open -> true
            LinkSlots.Decision.Wait -> false
            is LinkSlots.Decision.OpenAfterDropping -> true.also { drop(place.id, "sos") }
        }
    }

    /**
     * A second link under a short ID that is in use stands beside the first one until its handshake
     * has shown whether it is the same phone. Until then nothing is closed on its account.
     */
    private fun register(link: BleGattLinkCore, address: String?) {
        val peerId = link.peerSessionId.toHex()
        link.sourceKey = address ?: peerId
        if (peerId in SessionFaultInjection.outOfRange) {
            scope.launch { link.closeAndTell() }
            return
        }
        // A different link on the same device means the peer restarted iTantra or its Bluetooth:
        // its old session is gone, so our old link to it is stale.
        address?.let { addr ->
            linkedAddresses.filter { (other, otherAddr) -> otherAddr == addr && other !== link }.keys.forEach { stale ->
                metrics.record("link_superseded_same_device", mapOf("kept" to link.linkId, "dropped" to stale.linkId))
                links.remove(stale.peerName, stale)
                stale.closeKeepingConnection()
            }
        }
        val existing = links[peerId]
        if (existing != null && existing.state == PeerLink.State.READY) {
            metrics.record("link_duplicate", mapOf("older" to existing.linkId, "newer" to link.linkId, "apart_ms" to (link.readyAtNs - existing.readyAtNs) / 1_000_000))
            link.peerName = "$peerId~${link.linkId}"
        }
        link.onReplaces = { older -> replace(older, link) }
        links[link.peerName] = link
        address?.let { linkedAddresses[link] = it }
        onLinkReady(link)
        scope.launch {
            link.stateFlow.first { it == PeerLink.State.CLOSED || it == PeerLink.State.FAILED }
            longTrouble.onEnded(peerId, link.longRangeEnd(), clock.elapsedMs())
            links.remove(link.peerName, link)
            ending -= link
            linkedAddresses.remove(link)
            nameIsFree(peerId)
            lastVisitMs[peerId] = clock.elapsedMs()
            if (link.broke && clock.elapsedMs() - link.readyAtNs / 1_000_000 < plan.steadyLinkMs) pauses.onTrouble(peerId, clock.elapsedMs()) else pauses.onGood(peerId)
            // Two phones often connect to each other at the same moment, and one of the two connections is ended
            // before its handshake. That says nothing about the phone: the other connection will.
            if (!link.greeting) {
                neverAnswered -= peerId
                address?.let(silentCallers::onGreeted)
            } else if (!hasOther(peerId, address)) {
                neverAnswered[peerId] = clock.elapsedMs()
                address?.let { silentCallers.onSilent(it, clock.elapsedMs()) }
            }
            if (!links.containsKey(peerId)) sosLinks -= peerId
            publishStatus()
        }
        publishStatus()
    }

    /** Another connection to the same phone is open or being made. */
    private fun hasOther(peerId: String, address: String?): Boolean =
        peerId in connecting || links.values.any { it.peerSessionId.toHex() == peerId } ||
            address != null && (address in connectingAddresses || linkedAddresses.containsValue(address))

    /** A link that got a name of its own takes the plain one as soon as nobody else has it. */
    private fun nameIsFree(peerId: String) {
        if (links.containsKey(peerId)) return
        val (name, link) = links.entries.firstOrNull { it.value.peerSessionId.toHex() == peerId } ?: return
        if (links.putIfAbsent(peerId, link) != null) return
        link.peerName = peerId
        links.remove(name, link)
    }

    /** [link] was proven to lead to the same phone as [older]. The one that is kept has the name too. */
    private fun replace(older: BleGattLinkCore, link: BleGattLinkCore): Boolean {
        if (older === link) return true
        val decision = policy.onDuplicate(localShortId, link.peerSessionId, older.role, older.readyAtNs, link.role, link.readyAtNs, proven = true)
        if (decision == ConnectionRolePolicy.Duplicate.KEEP_OLDER && older.state == PeerLink.State.READY) return false
        metrics.record("link_replaced", mapOf("kept" to link.linkId, "dropped" to older.linkId))
        if (links[older.peerName] === older && older.peerSessionId.contentEquals(link.peerSessionId)) {
            links.remove(link.peerName, link)
            link.peerName = older.peerName
            links[link.peerName] = link
        }
        older.closeKeepingConnection()
        return true
    }

    /** Rotates the advertised ID (audit #7), only when no link is being set up or held. */
    private fun maybeRotateShortId(now: Long) {
        if (now - lastRotationMs < config.advertisedIdRotationMs) return
        // Someone may be on their way to this ID.
        if (signal.open || helping || connecting.isNotEmpty() || links.isNotEmpty() || server.activeLinkCount > 0) return
        localShortId = Primitives.randomBytes(LinkFrame.SHORT_ID_BYTES)
        lastRotationMs = now
        metrics.record("short_id_rotated", emptyMap())
        startAdvertising()
    }

    private fun publishPeers(now: Long) {
        mutablePeers.value = observations.map { (id, o) -> seen(id, o, now) }.sortedByDescending { it.rssi }
    }

    private fun seen(id: String, o: Observation, now: Long) = ObservedPeer(
        shortIdHex = id,
        rssi = o.hit.rssi,
        sosActive = o.hit.payload.sosActive,
        receiving = o.hit.payload.receiving,
        lastSeenAgoMs = now - o.lastSeenMs,
        linked = links.containsKey(id),
    )

    private fun publishStatus() {
        mutableStatus.value = DiscoveryStatus(
            advertising = when (val s = advertiser.status) {
                BleAdvertiser.Status.Advertising -> "advertising"
                BleAdvertiser.Status.Starting -> "starting"
                BleAdvertiser.Status.Stopped -> "stopped"
                is BleAdvertiser.Status.Failed -> "failed: ${s.reason}"
            },
            scanning = scanner.scanning,
            scanError = scanner.lastError,
            gattServer = serverUp,
            localShortIdHex = localShortId.toHex(),
            links = links.size,
        )
    }

    private companion object {
        const val MIN_SAMPLES = 3
        const val LONG_AGAIN_MS = 60_000L
        const val STILL_THERE_MS = 10_000L
        const val REVISIT_MS = 2 * 60_000L
        const val MAX_VISITS = 1_000
    }
}
