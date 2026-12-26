package com.chmod777.itantra.dtn

import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.BundleAckFrame
import com.chmod777.itantra.protocol.BundleFrame
import com.chmod777.itantra.protocol.BundleSummary
import com.chmod777.itantra.protocol.InventoryEndFrame
import com.chmod777.itantra.protocol.InventoryFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.TombstoneFrame
import com.chmod777.itantra.protocol.WantEntry
import com.chmod777.itantra.protocol.WantFrame
import com.chmod777.itantra.session.FrameSink
import com.chmod777.itantra.transport.SlidingWindowLimiter
import java.security.SecureRandom
import kotlinx.coroutines.channels.Channel

/**
 * Drives one encounter over one secure session (spec §24–§29):
 * both sides send a paginated inventory → each plans WANTs + tombstones →
 * holders serve bundles → receivers persist and hop-ACK.
 */
class DtnEncounter(
    private val node: DtnNode,
    private val sink: FrameSink,
    peerSessionKey: String,
    private val config: ProtocolConfig,
    private val clock: DtnClock,
    private val metrics: MetricsSink,
) {
    private val budget = SessionBudget(peerSessionKey)
    private val peerPages = LinkedHashMap<Long, MutableList<BundleSummary>>()
    /** What the peer still waits for, oldest first. Asking again changes nothing. */
    private val asked = LinkedHashMap<String, WantEntry>()
    /** Answers to the peer. They leave before the next message, and reading goes on meanwhile. */
    private val answers = Channel<ProtocolFrame>(MAX_ANSWERS)
    private val somethingToSend = Channel<Unit>(Channel.CONFLATED)
    private val inboundRounds = SlidingWindowLimiter(60_000, config.maxInboundRoundsPerMinute)
    private var lastRoundStartMs = Long.MIN_VALUE / 2
    private var malformed = 0

    /** Sends our inventory. Rate-limited so store churn cannot flood a peer. */
    suspend fun startRound(force: Boolean = false, everyMs: Long = config.minInventoryRoundIntervalMs): Boolean {
        val now = clock.elapsedMs()
        if (!force && now - lastRoundStartMs < everyMs) return false
        lastRoundStartMs = now
        val roundId = random.nextInt().toLong() and 0xFFFF_FFFFL
        val pages = node.inventory().chunked(config.inventoryPageSize).take(config.maxInventoryPages)
        pages.forEachIndexed { index, page -> sink.sendFrame(InventoryFrame(roundId, index, page)) }
        sink.sendFrame(InventoryEndFrame(roundId, pages.size))
        metrics.record("dtn_inventory_tx", mapOf("round" to roundId, "summaries" to pages.sumOf { it.size }, "pages" to pages.size))
        return true
    }

    /** Returns false when the peer misbehaved badly enough to drop the session. */
    suspend fun handle(frame: ProtocolFrame): Boolean {
        when (frame) {
            is InventoryFrame -> {
                if (!mayList(frame.roundId)) return strike("inventory rate")
                // Keep at most two in-flight rounds' pages.
                while (peerPages.size >= 2 && !peerPages.containsKey(frame.roundId)) peerPages.remove(peerPages.keys.first())
                val pages = peerPages.getOrPut(frame.roundId) { ArrayList() }
                if (pages.size + frame.summaries.size > config.inventoryPageSize * config.maxInventoryPages) return strike("inventory size")
                pages += frame.summaries
            }
            is InventoryEndFrame -> {
                if (!mayList(frame.roundId)) return strike("inventory rate")
                val summaries = peerPages.remove(frame.roundId) ?: emptyList()
                val plan = node.planEncounter(summaries, budget)
                plan.tombstones.forEach { answer(TombstoneFrame(it.encode())) }
                if (plan.wants.isNotEmpty()) answer(WantFrame(frame.roundId, plan.wants))
                metrics.record(
                    "dtn_inventory_rx",
                    mapOf("round" to frame.roundId, "summaries" to summaries.size, "wants" to plan.wants.size, "tombstones_tx" to plan.tombstones.size),
                )
            }
            is WantFrame -> {
                synchronized(asked) {
                    for (want in frame.wants) {
                        if (asked.size >= 2 * config.maxWantsPerEncounterRound) break
                        asked.putIfAbsent(want.bundleId.toHex() + want.ciphertextHash.toHex(), want)
                    }
                }
                somethingToSend.trySend(Unit)
            }
            is BundleFrame -> {
                val result = node.ingest(frame, budget)
                answer(result.ack)
                result.tombstones.forEach { answer(TombstoneFrame(it.encode())) }
                metrics.record("dtn_bundle_rx", mapOf("mode" to frame.mode.name, "bytes" to frame.immutableBytes.size, "ack" to result.ack.status.name))
            }
            is BundleAckFrame -> node.onAck(frame, budget)
            is TombstoneFrame -> {
                val applied = node.onTombstone(frame.tombstoneBytes)
                metrics.record("dtn_tombstone_rx", mapOf("applied" to applied))
            }
            else -> return true
        }
        return true
    }

    /** Every list counts once, whatever its pages are called and also when it has none. */
    private fun mayList(roundId: Long) = peerPages.containsKey(roundId) || inboundRounds.tryAcquire("inv", clock.elapsedMs())

    private suspend fun answer(frame: ProtocolFrame) {
        answers.send(frame)
        somethingToSend.trySend(Unit)
    }

    /**
     * Sends the answers and hands over what the peer asked for, one message at a time, until cancelled. Runs beside [handle], because
     * a full round takes more than a minute over Bluetooth, and an SOS that arrives or leaves meanwhile must not wait.
     */
    suspend fun serve(): Nothing {
        while (true) {
            while (serveOne()) Unit
            somethingToSend.receive()
        }
    }

    /** False when nothing is left to send. */
    suspend fun serveOne(): Boolean {
        answers.tryReceive().getOrNull()?.let {
            sink.sendFrame(it)
            return true
        }
        val want = synchronized(asked) { asked.entries.firstOrNull()?.also { asked.remove(it.key) }?.value } ?: return false
        val bundle = node.serveWant(want, budget) ?: return true
        val started = clock.monotonicNs()
        sink.sendFrame(bundle)
        metrics.record(
            "dtn_bundle_tx",
            mapOf("mode" to want.mode.name, "bytes" to bundle.immutableBytes.size, "tokens" to bundle.relayState.copyTokens, "send_ns" to clock.monotonicNs() - started),
        )
        return true
    }

    private fun strike(reason: String): Boolean {
        metrics.record("dtn_peer_strike", mapOf("reason" to reason))
        return ++malformed < config.maxMalformedFramesPerSession
    }

    companion object {
        /** More than this waits only when the peer takes nothing, and then reading its frames waits too. */
        private const val MAX_ANSWERS = 256
        private val random = SecureRandom()
    }
}
