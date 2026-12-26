package com.chmod777.itantra.rules

/** The notification that says iTantra is on. The user may swipe it away, and iTantra goes on without it. */
object StatusNotice {
    /**
     * How long after a swipe it comes back by itself, or null when it waits until something happens.
     * While the microphone is open it is what says so, and what stops it, so it is back at once.
     */
    fun backAfterMs(keepInformed: Boolean, microphoneOpen: Boolean, config: PlanConfig = PlanConfig.DEFAULT): Long? = when {
        microphoneOpen -> 0
        keepInformed -> config.statusBackMs
        else -> null
    }
}
