package com.chmod777.itantra.rules

/**
 * Tells a swipe from the left edge from everything else a finger does there: tapping, scrolling,
 * selecting text and holding a button. Distances are in the unit the caller measures in.
 */
class BackSwipe(private val edge: Float, private val slop: Float, private val goesBackAfter: Float, private val holdMs: Long) {
    enum class Is { UNDECIDED, SWIPE, SOMETHING_ELSE }

    private var startX = 0f
    private var startY = 0f
    private var startMs = 0L
    private var x = 0f
    var now = Is.SOMETHING_ELSE
        private set

    /** From 0 to 1, where 1 means that letting go now goes back. */
    val progress: Float get() = if (now == Is.SWIPE) ((x - startX) / goesBackAfter).coerceIn(0f, 1f) else 0f

    fun down(x: Float, y: Float, atMs: Long): Is {
        startX = x; startY = y; startMs = atMs; this.x = x
        now = if (x <= edge) Is.UNDECIDED else Is.SOMETHING_ELSE
        return now
    }

    fun moved(x: Float, y: Float, atMs: Long): Is {
        this.x = x
        if (now != Is.UNDECIDED) return now
        val across = x - startX
        val along = kotlin.math.abs(y - startY)
        now = when {
            // Whoever rests a finger first is holding a button or selecting text.
            atMs - startMs >= holdMs -> Is.SOMETHING_ELSE
            along > slop && along >= across -> Is.SOMETHING_ELSE
            across < -slop -> Is.SOMETHING_ELSE
            across > slop && across > 2 * along -> Is.SWIPE
            else -> Is.UNDECIDED
        }
        return now
    }

    /** True when this was a swipe that went far enough. Pulling back to the edge cancels it. */
    fun up(): Boolean = (now == Is.SWIPE && progress >= 1f).also { now = Is.SOMETHING_ELSE }
}
