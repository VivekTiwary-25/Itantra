package com.chmod777.itantra.rules

/** Counts what still arrives on a connection that has ended, and says when the count is worth a line in the log. */
class LatePieces(private val config: PlanConfig) {
    private var total = 0
    private var noted = 0
    private var notedAtMs = 0L

    /** One more came. The count so far when it should be written down now: the first time, then at most once a minute. */
    @Synchronized
    fun onPiece(nowMs: Long): Int? {
        total++
        if (noted > 0 && nowMs - notedAtMs < config.latePiecesEveryMs) return null
        notedAtMs = nowMs
        noted = total
        return total
    }

    /** No more will come. The count, unless it was written down already. */
    @Synchronized
    fun atEnd(): Int? {
        if (total == noted) return null
        noted = total
        return total
    }
}
