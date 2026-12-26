package com.chmod777.itantra.sos

import com.chmod777.itantra.rules.PlanConfig

/**
 * The time limit on one helper's accept, as kept by the phone that asked for help.
 *
 * The person who needs help decides alone, on their own clock. Whatever the helper's phone
 * claims, a promise that is not renewed runs out. [heldBeforeMs] is how long the same phone has
 * already been the helper of this SOS, so that leaving and accepting again gives no new time.
 */
class HelperPromise(private val config: PlanConfig, nowMs: Long, heldBeforeMs: Long = 0) {
    enum class State {
        /** Coming, and the promise is still good. */
        COMING,

        /** The link has been down too long. Others are asked, but this helper may carry on. */
        OUT_OF_CONTACT,

        /** They still say they are going, but it takes too long. Others are asked, but this helper may carry on. */
        LATE,

        /** With the person. The timer no longer runs. */
        ARRIVED,

        /** Did not answer in time. The helper is let go and asking starts again. */
        RELEASED,
    }

    /** Counted back by the time they held the place before. */
    val acceptedAtMs = nowMs - heldBeforeMs
    private var renewedAtMs = nowMs
    private var lostAtMs: Long? = null
    private var arrived = false
    private var graceUsed = false

    fun renewed(nowMs: Long) {
        renewedAtMs = nowMs
        graceUsed = false
    }

    fun arrived() { arrived = true }
    fun linkLost(nowMs: Long) { if (lostAtMs == null) lostAtMs = nowMs }

    /**
     * A phone that reconnects by itself has not answered "Still going?", so the time runs on. Only
     * if it ran out meanwhile is there a last chance to answer, and only one.
     */
    fun linkBack(nowMs: Long) {
        if (lostAtMs == null) return
        lostAtMs = null
        val lastChance = nowMs - config.helperPromptAfterMs
        if (renewedAtMs < lastChance && !graceUsed) {
            renewedAtMs = lastChance
            graceUsed = true
        }
    }

    fun stateAt(nowMs: Long): State {
        val lost = lostAtMs
        return when {
            arrived -> State.ARRIVED
            lost != null && nowMs - lost >= config.helperOutOfContactAfterMs -> State.OUT_OF_CONTACT
            lost == null && nowMs - renewedAtMs >= config.helperPromptAfterMs + config.helperAnswerWindowMs -> State.RELEASED
            nowMs - acceptedAtMs >= config.helperMaxMs -> State.LATE
            else -> State.COMING
        }
    }
}
