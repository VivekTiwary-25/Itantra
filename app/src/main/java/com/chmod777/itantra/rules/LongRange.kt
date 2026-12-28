package com.chmod777.itantra.rules

import java.util.concurrent.ConcurrentHashMap

/** How a connection sends, as the radio itself reports it. LONG: Bluetooth's Coded PHY, in both directions. */
enum class LinkPhy { UNKNOWN, NORMAL, LONG }

/** Whether this phone can do it at all. Android only knows while Bluetooth is on. */
enum class LongRangeSupport { YES, NO, NOT_KNOWN }

/**
 * Long range on one connection. It is made as always and works as always; only afterwards is Android asked
 * to change it. If that fails, nothing is lost: it stays as it was.
 *
 * Only the phone that made the connection asks. What is really in use is what the radio reports, because some
 * phones say that they can do it and do not.
 */
class LongRangeLink(private val config: PlanConfig, private val caller: Boolean) {
    enum class Step { NOTHING, ASK_LONG, READ, ASK_NORMAL }
    /** What it means that a connection broke now. */
    enum class End { NOTHING, WORKED, BY_THE_CHANGE }

    @Volatile var inUse = LinkPhy.UNKNOWN
        private set
    /** Asked often enough. This connection stays normal. */
    @Volatile var gaveUp = false
        private set
    private var wanted = false
    private var asks = 0
    private var normalAsks = 0
    private var askedAtMs: Long? = null
    private var lastAskMs: Long? = null
    private var read = false
    private var waitingSinceMs: Long? = null

    /** [both]: the switch is on in both phones. */
    @Synchronized
    fun agreed(both: Boolean) {
        if (both == wanted) return
        wanted = both
        askedAtMs = null
        // Somebody used the switch, so what was tried before says nothing any more.
        if (both) { asks = 0; gaveUp = false } else normalAsks = 0
    }

    @Synchronized
    fun onPhy(sendsCoded: Boolean, hearsCoded: Boolean) {
        val before = inUse
        inUse = if (sendsCoded && hearsCoded) LinkPhy.LONG else LinkPhy.NORMAL
        if (inUse == LinkPhy.LONG) {
            askedAtMs = null
            return
        }
        val askedHere = normalAsks > 0
        normalAsks = 0
        // Nobody here asked for that, so the other phone did. Its user may have switched it off.
        if (before == LinkPhy.LONG && wanted && !askedHere) gaveUp = true
    }

    /**
     * It broke at [nowMs]. Soon after the change was asked for, the change is to blame: the radio may even have
     * reported long range, and still nothing got through. Later on, people walk away.
     */
    @Synchronized
    fun end(nowMs: Long): End = when {
        lastAskMs?.let { nowMs - it < config.longRangeSettleMs } == true -> End.BY_THE_CHANGE
        inUse == LinkPhy.LONG -> End.WORKED
        else -> End.NOTHING
    }

    /** Call this about once a second. */
    @Synchronized
    fun tick(nowMs: Long): Step {
        val since = askedAtMs?.let { nowMs - it }
        if (!wanted) {
            if (inUse != LinkPhy.LONG || normalAsks >= config.longRangeAsks || since != null && since < config.longRangeAgainMs) return Step.NOTHING
            normalAsks++
            askedAtMs = nowMs
            return Step.ASK_NORMAL
        }
        if (!caller) {
            // It is told of every change, but not when the connection was made on long range from the start.
            val waited = nowMs - (waitingSinceMs ?: nowMs.also { waitingSinceMs = it })
            if (inUse != LinkPhy.UNKNOWN || read || waited < config.longRangeAnswerMs) return Step.NOTHING
            read = true
            return Step.READ
        }
        if (gaveUp || inUse == LinkPhy.LONG) return Step.NOTHING
        if (since != null && since >= config.longRangeAnswerMs && !read) {
            read = true
            return Step.READ
        }
        if (since != null && since < config.longRangeAgainMs) return Step.NOTHING
        if (asks >= config.longRangeAsks) {
            gaveUp = true
            return Step.NOTHING
        }
        asks++
        read = false
        askedAtMs = nowMs
        lastAskMs = nowMs
        return Step.ASK_LONG
    }
}

/** Phones on which the change itself broke the connection, more than once. They are left normal for a while. */
class LongRangeTrouble(private val config: PlanConfig) {
    private class Broke(val times: Int, val atMs: Long)
    private val phones = ConcurrentHashMap<String, Broke>()

    fun mayAsk(phone: String, nowMs: Long): Boolean = phones[phone]?.let { it.times < config.longRangeBreaks || nowMs - it.atMs >= config.longRangeRestMs } ?: true

    fun onEnded(phone: String, end: LongRangeLink.End, nowMs: Long) {
        if (end == LongRangeLink.End.WORKED) phones.remove(phone)
        if (end != LongRangeLink.End.BY_THE_CHANGE) return
        phones.entries.removeIf { nowMs - it.value.atMs >= config.longRangeRestMs }
        phones.compute(phone) { _, before -> Broke((before?.times ?: 0) + 1, nowMs) }
    }
}

/** With long range on, a phone sends two signals. The normal one is used wherever it can be heard. */
class TwoSignals(private val config: PlanConfig) {
    @Volatile private var normalAtMs: Long? = null
    @Volatile private var longAtMs: Long? = null

    fun onHeard(coded: Boolean, nowMs: Long) = if (coded) longAtMs = nowMs else normalAtMs = nowMs

    fun normalFresh(nowMs: Long) = normalAtMs?.let { nowMs - it < config.normalSignalFreshMs } == true

    /** It can only be reached by long range now. */
    fun onlyLong(nowMs: Long) = longAtMs != null && !normalFresh(nowMs)
}
