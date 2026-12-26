package com.chmod777.itantra.rules

/** [needed]: without it iTantra cannot do its work. [confirmed] when Android lets nobody read it and the user says that it is done. */
data class SetupStep(val id: String, val needed: Boolean, val done: Boolean, val confirmed: Boolean = false)

/** How far this phone is set up, as Home shows it. */
data class SetupProgress(val percent: Int, val color: Color) {
    /** RED: nothing more than the bare minimum. AMBER: more than that. GREEN: everything. */
    enum class Color { RED, AMBER, GREEN }

    val complete get() = color == Color.GREEN

    companion object {
        fun of(steps: List<SetupStep>): SetupProgress {
            if (steps.all { it.done }) return SetupProgress(100, Color.GREEN)
            val percent = (steps.count { it.done } * 100 / steps.size).coerceAtMost(99)
            val more = steps.filter { it.needed }.all { it.done } && steps.any { !it.needed && it.done }
            return SetupProgress(percent, if (more) Color.AMBER else Color.RED)
        }
    }
}

/**
 * "All setup requirements are complete" is said once. It comes back only after something was taken
 * away and completed again. [said] is kept by the caller, also when the app is closed.
 */
class SetupDone(var said: Boolean) {
    /** Whether the card belongs on Home now. */
    fun shows(complete: Boolean): Boolean {
        if (!complete) said = false
        return complete && !said
    }

    /** The X was tapped, or the user went somewhere else. */
    fun seen(complete: Boolean) { if (complete) said = true }
}
