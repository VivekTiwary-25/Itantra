package com.chmod777.itantra.rules

/**
 * How long one write on a connection may take. While the connection is new nobody knows how slow the radio
 * is, so it gets long. Afterwards its own last writes tell: where they were quick, one that hangs means that
 * the other phone has walked away, and its place is needed. Beside music or a call they were slow, and slow is not dead.
 */
class StepPatience(private val longMs: Long, private val shortMs: Long) {
    private val last = ArrayDeque<Long>()

    @Synchronized
    fun onDone(tookMs: Long) {
        last.addLast(tookMs)
        if (last.size > KEPT) last.removeFirst()
    }

    @Synchronized
    fun limitMs(isNew: Boolean, longRange: Boolean = false): Long =
        // Its earlier writes may have been normal ones, and at the edge of its reach much is sent again.
        if (isNew || longRange || last.isEmpty()) longMs else (shortMs + SHARE * last.max()).coerceAtMost(longMs)

    private companion object {
        const val KEPT = 5
        const val SHARE = 4
    }
}
