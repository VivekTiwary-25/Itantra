package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.people.BlockStore
import com.chmod777.itantra.people.BlockTags
import com.chmod777.itantra.people.PassCheck
import com.chmod777.itantra.people.PassHolder
import com.chmod777.itantra.people.PeopleManager
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosOfferFrame
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent

/** TEST DOUBLE for the database: outlives the engine, the way a file outlives the app. */
class MemorySosStore : SosStore {
    val headers = LinkedHashMap<String, SavedSos>()
    val lines = HashMap<String, MutableList<SosChatLine>>()
    /** How often something was written to the phone's storage. */
    var saves = 0

    override fun load() = headers.values.map {
        SavedSos(
            it.sosIdHex, it.mine, it.publicKey, it.signingSeed?.copyOf(), it.cancelSignature, it.personKey, it.words, it.startedWallMs,
            it.endedWallMs, it.phase, it.arrived, it.verified, it.resumeSecret, lines[it.sosIdHex].orEmpty().toList(), it.chatFrom, it.expected,
        )
    }

    override fun save(sos: SavedSos) {
        saves++
        headers[sos.sosIdHex] = SavedSos(
            sos.sosIdHex, sos.mine, sos.publicKey, sos.signingSeed?.copyOf(), sos.cancelSignature, sos.personKey, sos.words, sos.startedWallMs,
            sos.endedWallMs, sos.phase, sos.arrived, sos.verified, sos.resumeSecret, emptyList(), sos.chatFrom, sos.expected,
        )
    }

    override fun addLine(sosIdHex: String, line: SosChatLine) { lines.getOrPut(sosIdHex) { mutableListOf() } += line }

    override fun forgetWithoutChat(sosIdHex: String) {
        check(lines[sosIdHex].isNullOrEmpty())
        headers.remove(sosIdHex)
    }
}

/**
 * Phones running the real SOS engine on virtual time, with a TEST DOUBLE for Bluetooth: phones in
 * range hear each other, and connect when an engine asks for it. Frames really are encoded and
 * decoded. Fifteen minutes pass in milliseconds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SosWorld(
    private val test: TestScope,
    private val config: ProtocolConfig = ProtocolConfig.DEFAULT,
    /** Block tags and passes also for SOS. Without them an SOS is shown at once. */
    private val withPeople: Boolean = false,
    private val passCheck: PassCheck = PassCheck(emptyList()),
    private val metrics: MetricsSink = MetricsSink.NONE,
    private val plan: PlanConfig = PlanConfig.DEFAULT,
) {
    val clock = FakeClock()
    val phones = mutableListOf<Phone>()
    /** Phones whose app shows no pass. Only for a world without [withPeople], where every other phone shows one. */
    val unproven = mutableSetOf<Phone>()
    private var links = 0
    /** Set false to connect phones by hand with [link]. */
    var autoConnect = true

    inner class Link(val owner: Phone, val peer: Phone, override val linkId: String, override val handshakeHash: ByteArray) : SessionHandle {
        lateinit var other: Link
        var first = false
        override val peerSessionKey = peer.sessionKey
        override val transportKind = TransportKind.IN_MEMORY_TEST
        override val peerShortIdHex = peer.shortId
        override val sourceKey = "device-${peer.name}"
        override val capabilities = PeerCapabilities(ProtocolConfig.DEFAULT.protocolMajor, PeerCapabilities.flagsFor(peer.receiving))
        override val openedAtNs = 0L
        override val negotiatedMtu: Int? = null
        override val weCalled get() = first
        override suspend fun close() = unlink(owner, peer)
        override suspend fun sendFrame(frame: ProtocolFrame) {
            if (this !in owner.live || owner.losesFrames) return
            val received = ProtocolFrame.decode(frame.encode(), config)
            owner.sent += peer.name to received
            if (received.type in peer.people.frameTypes) peer.people.onFrame(other, received) else peer.sos.onFrame(other, received)
        }
    }

    inner class Phone(val name: String, var receiving: SosReceiving, var signalDbm: Int) : SosRadio {
        var store = MemorySosStore()
        /** Stays the same when the app is reinstalled, like ANDROID_ID. */
        var phoneId: ByteArray? = Primitives.sha256("phone-$name".toByteArray()).copyOf(8)
        var identity = LocalIdentity.generate(name)
        var contacts = InMemoryTrustedContactStore()
        var blocks = BlockStore.InMemory()
        private var blockSeed = Primitives.randomBytes(32)
        var pass: PassHolder = PassHolder.None
        lateinit var tags: BlockTags
        lateinit var people: PeopleManager
        val live = mutableListOf<Link>()
        val sent = mutableListOf<Pair<String, ProtocolFrame>>()
        val events = mutableListOf<SosEvent>()
        val outOfRange = mutableSetOf<Phone>()
        /** Signals an attacker sends out. The last signal heard under a short ID is the one that counts. */
        val fakeSignals = mutableListOf<NearbyPhone>()
        var sessionKey = "key-$name-0"
        var shortId = newShortId(0)
        private var starts = 0
        var wanted = emptySet<String>()
        var kept = emptySet<String>()
        /** What this phone sends is lost, as in the last moment of a connection. */
        var losesFrames = false
        lateinit var scope: CoroutineScope
        lateinit var sos: SosManager

        init { boot() }

        private fun boot() {
            scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]))
            tags = BlockTags(phoneId, blockSeed)
            people = PeopleManager(
                scope, clock, metrics, this, { identity }, { SosShared.bytes(shortId) }, contacts, blocks, tags,
                object : PassHolder {
                    override val pass get() = this@Phone.pass.pass
                    override fun sign(data: ByteArray) = this@Phone.pass.sign(data)
                },
                passCheck,
            )
            scope.launch { people.wants.collect { connect(it) } }
            val forSos = if (!withPeople) object : SosPeople by SosPeople.None {
                override fun isRealApp(sessionKey: String) = phones.any { it.sessionKey == sessionKey && it !in unproven }
            } else object : SosPeople {
                override fun keyFor(channel: ByteArray) = tags.keyFor(channel)
                override fun tagFor(receiver: ByteArray, signature: ByteArray, channel: ByteArray) = tags.tagFor(receiver, signature, channel)
                override fun isBlocked(tagHex: String) = blocks.blocksSos(tagHex)
                override fun isRealApp(sessionKey: String) = sessionKey in people.realAppSessions.value
            }
            sos = SosManager(scope, clock, config, MetricsSink.NONE, this, store, plan, forSos).also { it.receiving = receiving }
            scope.launch { sos.events.collect { events += it } }
            scope.launch { people.blocksChanged.collect { sos.onBlocksChanged() } }
        }

        private fun newShortId(start: Int) = Primitives.sha256("id-$name-$start".toByteArray()).copyOf(8).toHex()

        /** Deletes the app with all its data, and installs it again. */
        fun reinstall() {
            store = MemorySosStore()
            identity = LocalIdentity.generate(name)
            contacts = InMemoryTrustedContactStore()
            blocks = BlockStore.InMemory()
            blockSeed = Primitives.randomBytes(32)
            restart()
        }

        fun hears(other: Phone) = other !== this && other !in outOfRange && this !in other.outOfRange
        override fun sessions(): List<SessionHandle> = live.toList()
        override fun nearby() = phones.filter { hears(it) }.map {
            val signal = it.sos.signal.value
            NearbyPhone(it.shortId, it.signalDbm, it.receiving, signal.open, signal.help)
        }.filter { real -> fakeSignals.none { it.shortIdHex == real.shortIdHex } } + fakeSignals

        /** Signals that connect when asked and then never say a word. The connection is ended after [ProtocolConfig]'s time for a greeting. */
        private val greetingSince = mutableMapOf<String, Long>()
        private fun meetSilentPhones(connectTo: Set<String>) {
            for (id in connectTo) if (id in silentPhones && greetingSince.putIfAbsent(id, clock.elapsedMs()) == null) scope.launch {
                delay(plan.helloMs)
                fakeSignals.replaceAll { if (it.shortIdHex == id) it.copy(silentAtMs = clock.elapsedMs()) else it }
                greetingSince -= id
            }
        }
        val silentPhones = mutableSetOf<String>()

        override fun setNeeds(connectTo: Set<String>, keep: Set<String>) {
            meetSilentPhones(connectTo)
            wanted = connectTo
            kept = keep
            connect(connectTo)
        }

        private fun connect(connectTo: Set<String>) {
            if (!autoConnect || connectTo.isEmpty()) return
            scope.launch { phones.filter { it.shortId in connectTo && hears(it) }.forEach { link(this@Phone, it) } }
        }

        /** The app is killed and started again, or the whole phone is. */
        fun restart() {
            live.toList().forEach { unlink(this, it.peer) }
            scope.cancel()
            starts++
            sessionKey = "key-$name-$starts"
            shortId = newShortId(starts)
            boot()
            test.runCurrent()
        }

        fun walkAway(from: Phone) {
            outOfRange += from
            unlink(this, from)
        }

        fun comeBack(to: Phone) { outOfRange -= to }

        val mine get() = sos.outgoing.value
        val list get() = sos.incomingOffers.value
        fun offersFrom(phone: Phone) = phone.sent.count { it.first == name && it.second is SosOfferFrame }
        inline fun <reified E : SosEvent> count() = events.count { it is E }
    }

    fun phone(name: String, receiving: SosReceiving = SosReceiving.NORMAL, signalDbm: Int = -60) =
        Phone(name, receiving, signalDbm).also { phones += it }

    fun link(a: Phone, b: Phone) {
        if (a.live.any { it.peer === b }) return
        val hash = Primitives.sha256("link-${links++}".toByteArray())
        val ab = Link(a, b, "l$links", hash)
        val ba = Link(b, a, "l$links", hash)
        ab.first = true
        ab.other = ba
        ba.other = ab
        a.live += ab
        b.live += ba
        a.people.onSessionOpened(ab)
        b.people.onSessionOpened(ba)
        a.sos.onSessionOpened(ab)
        b.sos.onSessionOpened(ba)
    }

    fun unlink(a: Phone, b: Phone) {
        val ab = a.live.firstOrNull { it.peer === b } ?: return
        a.live -= ab
        b.live -= ab.other
        a.people.onSessionClosed(ab)
        b.people.onSessionClosed(ab.other)
        a.sos.onSessionClosed(ab)
        b.sos.onSessionClosed(ab.other)
    }

    fun run(seconds: Int) = repeat(seconds) {
        clock.advance(1_000)
        test.advanceTimeBy(1_000)
        test.runCurrent()
    }

    /** [helper] sees the sender's SOS and accepts it. */
    fun accept(helper: Phone, sender: Phone): AcceptResult = helper.sos.accept(sender.mine!!.sosIdHex).also { test.runCurrent() }
}

/** A correctly signed offer from some other phone, made for the connection with [channel]. */
fun signedOffer(channel: ByteArray, seed: ByteArray = Primitives.randomBytes(32), ageMs: Long = 0, round: Int = 0): SosOfferFrame {
    val key = Primitives.ed25519PublicKey(seed)
    val id = SosShared.idFor(key)
    val signature = Primitives.ed25519Sign(seed, com.chmod777.itantra.crypto.Domains.SOS_OFFER, SosOfferFrame.signedBytes(id, round, "hi", key, channel))
    return SosOfferFrame(id, round, "hi", ageMs, key, signature)
}

fun SosOfferFrame.idHex() = sosId.toHex()
