package com.chmod777.itantra.rules

/**
 * Some makers stop an app completely while the phone lies on the table. Android starts nothing of it
 * again until somebody opens it, so the only moment to say so is the next time iTantra comes up.
 */
object StoppedNotice {
    /** Between these two moments nothing could reach this phone. */
    data class Gap(val fromMs: Long, val untilMs: Long)

    /**
     * [endedMs]: when Android says the app's last process ended. [wasOn]: iTantra had not been switched
     * off before that. [bootedMs], [updatedMs]: a restart and an update end every app, and are no fault.
     */
    fun gap(endedMs: Long?, wasOn: Boolean, backMs: Long, bootedMs: Long, updatedMs: Long, config: PlanConfig = PlanConfig()): Gap? {
        if (endedMs == null || !wasOn) return null
        if (endedMs <= bootedMs || updatedMs >= endedMs - config.stoppedNoticeAfterMs) return null
        // Android itself brings an app back within seconds, for example when memory was short.
        return if (backMs - endedMs >= config.stoppedNoticeAfterMs) Gap(endedMs, backMs) else null
    }
}
