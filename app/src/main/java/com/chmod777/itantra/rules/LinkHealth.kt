package com.chmod777.itantra.rules

import com.chmod777.itantra.protocol.ProtocolConfig

/**
 * Is the other phone still hearing this one? Android can report every send as delivered while nothing
 * reaches the other app any more. That happened when headphones connected to one of two phones and
 * changed its list of Bluetooth services.
 *
 * So the other phone is asked from time to time, and soon after something was sent that matters. Silence
 * alone never ends a connection. A question that stays unanswered does, and a slow connection gets more
 * time to answer. Only time during which this phone is awake counts.
 */
class LinkHealth(private val config: ProtocolConfig, nowMs: Long, heardAtMs: Long = 0) {
    enum class Step { NOTHING, ASK, END }

    private var lastTickMs = nowMs
    private var awakeMs = 0L
    private var lastHeardMs = heardAtMs
    private var heardAwakeMs = 0L
    private var dueMs = config.linkProofEveryMs
    private var provenMs = 0L
    /** Questions sent since the last answer. */
    var asked = 0
        private set
    private var askedAtMs = 0L
    private var patienceMs = 0L
    /** What was sent after the open question is not covered by its answer. */
    private var nextDueMs: Long? = null

    /** Something was sent that the other phone has to know. */
    @Synchronized
    fun onSent(urgent: Boolean) {
        val due = awakeMs + if (urgent) config.linkCheckAfterSosMs else config.linkCheckAfterMessageMs
        if (asked == 0) dueMs = minOf(dueMs, due) else nextDueMs = minOf(nextDueMs ?: due, due)
    }

    /**
     * Call this about once a second. [heardAtMs]: when anything last arrived, also a part of a frame.
     * [mustWork]: there is an SOS on this connection. The other phone may be of a version that asks nothing itself.
     */
    @Synchronized
    fun tick(nowMs: Long, heardAtMs: Long, mustWork: Boolean = false): Step {
        // A phone whose processor slept did not listen either.
        awakeMs += (nowMs - lastTickMs).coerceIn(0, 2 * config.linkTickMs)
        lastTickMs = nowMs
        if (heardAtMs != lastHeardMs) {
            lastHeardMs = heardAtMs
            heardAwakeMs = awakeMs
        }
        if (asked == 0) return if (awakeMs >= dueMs || mustWork && awakeMs - provenMs >= config.linkProofSosMs) Step.ASK else Step.NOTHING
        // The answer may be waiting behind something long that is still coming in.
        val from = if (asked == 1) heardAwakeMs.coerceIn(askedAtMs, askedAtMs + 2 * patienceMs) else askedAtMs
        if (awakeMs - from < patienceMs) return Step.NOTHING
        return if (asked < config.linkQuestions) Step.ASK else Step.END
    }

    /** Call this before sending the question: the answer can be here before Android says that it left. */
    @Synchronized
    fun onAsking() {
        asked++
        askedAtMs = awakeMs
    }

    /** The question left. [sendingMs]: how long that took, which says how slow this connection is. */
    @Synchronized
    fun onAsked(nowMs: Long, sendingMs: Long, longRange: Boolean = false) {
        lastTickMs = nowMs
        if (asked == 0) return // Answered already.
        askedAtMs = awakeMs
        patienceMs = (if (longRange) config.linkAnswerLongRangeMs else config.linkAnswerMs) + SLOWNESS * sendingMs
    }

    @Synchronized
    fun onAnswer() {
        asked = 0
        provenMs = awakeMs
        dueMs = minOf(awakeMs + config.linkProofEveryMs, nextDueMs ?: Long.MAX_VALUE)
        nextDueMs = null
    }

    private companion object { const val SLOWNESS = 4 }
}
