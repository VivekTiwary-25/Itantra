package com.chmod777.itantra.rules

/** How often the two phones of a connection meet. FAST costs battery in both of them. */
enum class LinkSpeed { FAST, BALANCED }

/**
 * A connection is fast while it is needed, and calmer once nothing has happened on it for a while. It speeds up
 * at once and slows down late, because every change costs something too. When in doubt it stays fast.
 *
 * Tell it what happens, then ask [next]. Slowing down needs somebody who asks from time to time, about once a second.
 */
class LinkPace(nowMs: Long, private val quietMs: Long = 10_000) {
    class Change(val speed: LinkSpeed, val why: String)

    /** What Android accepted last. Null: nothing yet. */
    private var asked: LinkSpeed? = null
    private var greeting = true
    private var longRange = false
    private var held: String? = null
    private var neededAtMs = nowMs
    private var neededFor = "greeting"
    private var unfinishedBytes = 0

    /** Something is about to be sent that does not come by itself every half minute, or an SOS came in. */
    @Synchronized
    fun onNeeded(nowMs: Long, sos: Boolean) = needed(nowMs, if (sos) "sos" else "sending")

    /**
     * A piece came in. Only from its length can it be told that a message is coming and not the usual list, and
     * whoever waits for a shorter message has just asked for it.
     */
    @Synchronized
    fun onPiece(nowMs: Long, bytes: Int, complete: Boolean) {
        unfinishedBytes = if (complete) 0 else unfinishedBytes + bytes
        if (unfinishedBytes > LONGEST_LIST_BYTES) needed(nowMs, "receiving")
    }

    /** How things are now. [sending] alone does not speed it up: it may be the regular question whether anyone is there. */
    @Synchronized
    fun onTick(nowMs: Long, greeting: Boolean, sending: Boolean, sos: Boolean, live: Boolean) {
        // Also right after the greeting: the first exchange comes then.
        if (greeting || this.greeting) needed(nowMs, "greeting")
        this.greeting = greeting
        held = if (sos) "sos" else if (live) "live" else null
        held?.let { needed(nowMs, it) }
        if (sending && asked == LinkSpeed.FAST) neededAtMs = nowMs
    }

    /** One long range packet can last longer than the pause between two fast meetings, so long range is never fast. */
    @Synchronized
    fun onLongRange(nowMs: Long, on: Boolean) {
        if (on == longRange) return
        longRange = on
        if (!on) needed(nowMs, "normal range")
    }

    /** What to ask Android for now, or null when it is right as it is. */
    @Synchronized
    fun next(nowMs: Long): Change? {
        val change = when {
            longRange -> Change(LinkSpeed.BALANCED, "long range")
            greeting || held != null || nowMs - neededAtMs < quietMs -> Change(LinkSpeed.FAST, held ?: neededFor)
            else -> Change(LinkSpeed.BALANCED, "quiet")
        }
        return change.takeIf { it.speed != asked }
    }

    /** [ok]: Android took it. If not, [next] says it again: speeding up at once, slowing down after another quiet while. */
    @Synchronized
    fun onAsked(nowMs: Long, change: Change, ok: Boolean) {
        if (ok) asked = change.speed else if (change.speed == LinkSpeed.BALANCED) neededAtMs = nowMs
    }

    private fun needed(nowMs: Long, why: String) {
        neededAtMs = nowMs
        neededFor = why
    }

    private companion object {
        /** One page of the list that phones send each other every half minute: 32 entries of about 90 bytes. */
        const val LONGEST_LIST_BYTES = 3_072
    }
}
