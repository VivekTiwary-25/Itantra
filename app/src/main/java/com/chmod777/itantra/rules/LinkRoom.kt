package com.chmod777.itantra.rules

import kotlin.random.Random

/**
 * How many connections this phone has room for. Headphones, a watch or a mouse take some, and Android
 * does not say how many are left: it only refuses the next one. So this is learnt from refusals, and
 * after a while one more is tried again.
 */
class LinkRoom(private val config: PlanConfig) {
    private var learnt: Int? = null
    private var untilMs = 0L
    private var again = 0
    /** One place more than is known to work is being tried. */
    private var trying = false
    /** Phones that could not be reached in time, since the last connection that worked. */
    private val unreached = HashSet<String>()

    @Synchronized
    fun places(nowMs: Long): Int {
        val now = learnt ?: return config.maxLinks
        if (nowMs < untilMs) return now
        // One more at a time. If that is refused too, the next try comes later.
        untilMs = nowMs + config.roomForgottenMs
        learnt = (now + 1).takeIf { it < config.maxLinks }
        trying = true
        return learnt ?: config.maxLinks
    }

    /** A connection was made beside [others] that are open. */
    @Synchronized
    fun onConnected(others: Int) {
        unreached.clear()
        val now = learnt ?: return
        if (others + 1 < now) return
        learnt = (others + 1).takeIf { it < config.maxLinks }
        trying = false
        again = 0
    }

    /**
     * Beside [others] that are open or being made, one more did not work. [atOnce]: Android said no
     * straight away, more than once. Otherwise the phone may just be far away, and it takes two of them.
     * True when this phone now believes in less room than before.
     */
    @Synchronized
    fun onRefused(peer: String, others: Int, atOnce: Boolean, nowMs: Long): Boolean {
        if (!atOnce) {
            if (unreached.size < MAX_REMEMBERED) unreached += peer
            if (others == 0 || unreached.size < 2) return false
        }
        val room = others.coerceIn(1, config.maxLinks)
        val before = learnt ?: config.maxLinks
        if (room >= before) return false
        again = if (trying) (again + 1).coerceAtMost(MAX_AGAIN) else 0
        trying = false
        learnt = room.takeIf { it < config.maxLinks }
        untilMs = nowMs + (config.roomForgottenMs shl again)
        unreached.clear()
        return true
    }

    private companion object {
        const val MAX_AGAIN = 3
        const val MAX_REMEMBERED = 16
    }
}

/**
 * A phone that could not be reached, or whose connection broke at once, is tried again after a pause
 * that grows. An SOS never waits long.
 */
class ConnectPauses(private val config: PlanConfig, private val random: Random = Random.Default) {
    private class Trouble(var times: Int, var atMs: Long, var share: Double)
    private val troubles = HashMap<String, Trouble>()

    @Synchronized
    fun mayTry(peer: String, nowMs: Long, forSos: Boolean): Boolean {
        val trouble = troubles[peer] ?: return true
        return nowMs - trouble.atMs >= pauseMs(trouble, forSos)
    }

    private fun pauseMs(trouble: Trouble, forSos: Boolean): Long {
        val full = config.connectPausesMs[(trouble.times - 1).coerceIn(config.connectPausesMs.indices)]
        // Two phones that wait equally long would call each other at the same moment again.
        return ((if (forSos) minOf(full, config.connectPauseSosMs) else full) * trouble.share).toLong()
    }

    @Synchronized
    fun onTrouble(peer: String, nowMs: Long) {
        if (troubles.size >= MAX_KEPT) troubles.values.removeIf { nowMs - it.atMs > config.connectPausesMs.last() }
        val trouble = troubles.getOrPut(peer) { Trouble(0, nowMs, 1.0) }
        trouble.times++
        trouble.atMs = nowMs
        trouble.share = 1 - random.nextDouble() / 2
    }

    @Synchronized
    fun onGood(peer: String) { troubles.remove(peer) }

    private companion object { const val MAX_KEPT = 1_000 }
}
