package com.chmod777.itantra.session

import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.dtn.DeliveryState
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.metrics.ProbeService
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.sos.SosManager
import com.chmod777.itantra.sos.SosRadio
import com.chmod777.itantra.testing.InMemoryDtnStore
import com.chmod777.itantra.testing.InMemoryPeerLink
import com.chmod777.itantra.testing.InMemoryTrustedContactStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two real phones stayed connected while nothing from one of them arrived at the other any more, and
 * every send was reported as delivered. Whatever is lost that way has to arrive on the next connection.
 */
class OneWayLinkTest {
    /** A second here is about 40 ms, so that nobody waits for minutes. */
    private val quick = ProtocolConfig.DEFAULT.copy(
        minInventoryRoundIntervalMs = 50, periodicInventoryRoundMs = 1_000, maxInboundRoundsPerMinute = 5_000, noiseHandshakesPerPeerPerMinute = 100,
        linkTickMs = 20, linkProofEveryMs = 1_500, linkProofSosMs = 400, linkCheckAfterMessageMs = 300, linkCheckAfterSosMs = 100, linkAnswerMs = 400,
    )
    /** Like the build that friends have: it answers a question and asks none. */
    private val old = quick.copy(linkProofEveryMs = 1L shl 50, linkProofSosMs = 1L shl 50, linkCheckAfterMessageMs = 1L shl 50, linkCheckAfterSosMs = 1L shl 50)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = object : DtnClock {
        override fun elapsedMs() = System.nanoTime() / 1_000_000
        override fun bootCount() = 1
        override fun wallMs() = System.currentTimeMillis()
        override fun monotonicNs() = System.nanoTime()
    }

    private inner class Phone(name: String, val id: ByteArray, config: ProtocolConfig, mayTalk: (String) -> Boolean = { true }) {
        /** How many questions were open at every question that was sent. */
        val questions = java.util.concurrent.CopyOnWriteArrayList<Int>()
        private val counting = object : MetricsSink {
            override fun record(event: String, fields: Map<String, Any?>) { if (event == "link_check") questions += fields["question"] as Int }
        }
        val identity = LocalIdentity.generate(name)
        val contacts = InMemoryTrustedContactStore()
        val store = InMemoryDtnStore()
        val dtn = DtnNode(identity, contacts, store, clock, config)
        lateinit var core: NetworkingCore
        val probes = ProbeService(clock, MetricsSink.NONE, config) { core.sessionHandles() }
        val sos = SosManager(scope, clock, config, MetricsSink.NONE, object : SosRadio by SosRadio.Silent { override fun sessions() = core.sessionHandles() }).also { it.receiving = SosReceiving.NORMAL }

        init {
            core = NetworkingCore(
                scope, dtn, config, clock, counting, listOf(probes, sos), NoiseStaticKey.generate(),
                PeerCapabilities(config.protocolMajor, PeerCapabilities.FLAG_DTN_RELAY or PeerCapabilities.flagsFor(SosReceiving.NORMAL)), mayTalk,
            )
            core.start()
        }

        fun trust(other: Phone) {
            contacts.upsert(TrustedContact.fromVerifiedCapsule(ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(other.identity.signedCapsule())), "x", 0))
        }
    }

    /** [a] made the connection. Like the radio, it connects again as soon as neither has one. */
    private inner class Two(aConfig: ProtocolConfig = quick, bConfig: ProtocolConfig = quick, mayTalk: (String) -> Boolean = { true }) {
        val a = Phone("A", ByteArray(8) { 1 }, aConfig, mayTalk)
        val b = Phone("B", ByteArray(8) { 2 }, bConfig, mayTalk)
        var connections = 0
        lateinit var fromA: InMemoryPeerLink
        lateinit var fromB: InMemoryPeerLink

        init {
            a.trust(b)
            b.trust(a)
            scope.launch {
                while (isActive) {
                    if (a.core.sessionHandles().isEmpty() && b.core.sessionHandles().isEmpty()) {
                        val (x, y) = InMemoryPeerLink.pair(a.id, b.id, quick, attPayloadBytes = 200)
                        fromA = x
                        fromB = y
                        connections++
                        a.core.attach(x)
                        b.core.attach(y)
                        delay(300)
                    }
                    delay(20)
                }
            }
        }

        suspend fun connected() = waitFor("connected") { a.core.sessionHandles().size == 1 && b.core.sessionHandles().size == 1 }
    }

    private suspend fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + WAIT_NS
        while (!condition()) {
            if (System.nanoTime() > until) throw AssertionError("waited in vain: $what")
            delay(10)
        }
    }

    @After
    fun tearDown() = scope.cancel()

    /** From here on nothing arrives any more from A, or from B. */
    private suspend fun Two.lose(fromA: Boolean) {
        connected()
        delay(200)
        (if (fromA) this.fromA else this.fromB).intoTheVoid = true
    }

    private fun message(fromA: Boolean, aConfig: ProtocolConfig = quick, bConfig: ProtocolConfig = quick) = runBlocking<Unit> {
        val two = Two(aConfig, bConfig)
        two.lose(fromA)
        val (from, to) = if (fromA) two.a to two.b else two.b to two.a
        val out = from.dtn.createMessage(to.identity.nodeId, "Are you there?", "en")
        waitFor("the message arrives") { to.dtn.deliveredMessages().isNotEmpty() }
        waitFor("and is marked as delivered") { from.store.outgoing(out.bundleId)?.state == DeliveryState.DELIVERED }
        assertEquals(2, two.connections)
    }

    @Test fun aMessageFromTheCallerIsRecovered() = message(fromA = true)
    @Test fun aMessageFromTheCalledIsRecovered() = message(fromA = false)
    @Test fun alsoWhenOnlyTheCallerHasTheNewVersion() = message(fromA = false, bConfig = old)
    @Test fun alsoWhenOnlyTheCalledHasTheNewVersion() = message(fromA = false, aConfig = old)
    @Test fun alsoTheOtherWayRound() = message(fromA = true, aConfig = old)

    /** A needs help and B can give it. Everything after [step] is lost in one direction. */
    private fun sos(step: Int, fromA: Boolean, aConfig: ProtocolConfig = quick, bConfig: ProtocolConfig = quick) = runBlocking<Unit> {
        val two = Two(aConfig, bConfig)
        two.connected()
        if (step == 0) two.lose(fromA)
        two.a.sos.startSos(null, "en")
        waitFor("the SOS arrives") { two.b.sos.incomingOffers.value.isNotEmpty() }
        if (step == 1) two.lose(fromA)
        val id = two.b.sos.incomingOffers.value.first().sosIdHex
        two.b.sos.accept(id)
        waitFor("somebody is coming") { two.a.sos.outgoing.value?.help == HelpState.COMING }
        if (step == 2) two.lose(fromA)
        waitFor("both show the same code") { two.a.sos.outgoing.value?.shortAuthString.let { it != null && it == two.b.sos.incomingOffers.value.first().shortAuthString } }
        if (step == 3) two.lose(fromA)
        two.a.sos.sendChat(id, "I am behind the school", "en")
        two.b.sos.sendChat(id, "Two minutes", "en")
        waitFor("both lines arrive") { two.a.sos.outgoing.value!!.chat.size == 2 && two.b.sos.incomingOffers.value.first().chat.size == 2 }
        assertTrue("${two.connections} connections", two.connections in 2..3)
    }

    @Test fun anOfferIsRecovered() = sos(0, fromA = true)
    @Test fun theAnswerToAnOfferIsRecovered() = sos(0, fromA = false)
    @Test fun anAcceptIsRecovered() = sos(1, fromA = false)
    @Test fun theAcceptOfAnOlderVersionIsRecovered() = sos(1, fromA = false, bConfig = old)
    @Test fun chatFromAnOlderVersionIsRecovered() = sos(3, fromA = false, bConfig = old)
    @Test fun aConfirmationIsRecovered() = sos(1, fromA = true)
    @Test fun aCodeIsRecovered() = sos(2, fromA = true)
    @Test fun aCodeIsRecoveredTheOtherWay() = sos(2, fromA = false)
    @Test fun chatIsRecovered() = sos(3, fromA = true)
    @Test fun chatIsRecoveredTheOtherWay() = sos(3, fromA = false)

    @Test
    fun aSilentConnectionIsNoticedWithoutAnythingToSend() = runBlocking<Unit> {
        val two = Two()
        two.lose(fromA = false)
        waitFor("a new connection") { two.connections == 2 }
        two.connected()
    }

    @Test
    fun aHealthyQuietConnectionStaysOpen() = runBlocking<Unit> {
        // No lists either, as when both phones are asleep.
        val still = quick.copy(periodicInventoryRoundMs = 1L shl 50)
        val two = Two(still, still)
        two.connected()
        delay(6_000)
        assertEquals(1, two.connections)
        assertEquals(1, two.a.core.sessionHandles().size)
    }

    @Test
    fun aSlowConnectionStaysOpen() = runBlocking<Unit> {
        val two = Two()
        two.connected()
        // Ten times what the check normally waits for, in proportion: every frame takes 4 "seconds".
        two.fromA.msPerFrame = 160
        two.fromB.msPerFrame = 160
        repeat(8) { two.a.dtn.createMessage(two.b.identity.nodeId, "message $it", "en") }
        waitFor("all arrive") { two.b.dtn.deliveredMessages().size == 8 }
        delay(2_000)
        assertEquals(1, two.connections)
    }

    /** On a real phone the answer can be here before Android says that the question left. */
    @Test
    fun anAnswerThatIsFasterThanTheReportOfSendingCounts() = runBlocking<Unit> {
        val two = Two(bConfig = old)
        two.connected()
        two.fromA.reportsSentAfterMs = 60
        delay(200)
        two.a.questions.clear()
        delay(5_000)
        assertTrue("${two.a.questions}", two.a.questions.isNotEmpty() && two.a.questions.all { it == 1 })
        assertEquals(1, two.connections)
    }

    /** With passes required, two phones that have not shown one must not end each other's connection for that. */
    @Test
    fun aPhoneWithoutAPassAnswersToo() = runBlocking<Unit> {
        val two = Two(mayTalk = { false })
        two.connected()
        delay(4_000)
        assertEquals(1, two.connections)
    }

    private companion object { const val WAIT_NS = 12_000_000_000L }
}
