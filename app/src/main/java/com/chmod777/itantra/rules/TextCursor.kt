package com.chmod777.itantra.rules

/** Where the cursor goes when somebody else than the keyboard changes the text, and what has to be scrolled for it to be seen. */
object TextCursor {
    /** The place in [new] that [at] had in [old]. New text exactly at the cursor goes in before it, as with typing. */
    fun follow(old: String, new: String, at: Int): Int {
        val shorter = minOf(old.length, new.length)
        var start = 0
        while (start < shorter && old[start] == new[start]) start++
        var end = 0
        while (end < shorter - start && old[old.length - 1 - end] == new[new.length - 1 - end]) end++
        return when {
            at < start -> at
            at >= old.length - end -> at + new.length - old.length
            else -> new.length - end
        }
    }

    /** The scroll position at which the line from [top] to [bottom] is inside the window with [margin] to spare. It moves as little as possible. */
    fun scrollFor(top: Float, bottom: Float, scroll: Int, window: Int, margin: Float): Int = when {
        // A window with hardly room for the line shows the line.
        bottom - top + margin * 2 >= window -> (bottom - window).toInt()
        top - margin < scroll -> (top - margin).toInt()
        bottom + margin > scroll + window -> kotlin.math.ceil(bottom + margin - window).toInt()
        else -> scroll
    }.coerceAtLeast(0)
}
