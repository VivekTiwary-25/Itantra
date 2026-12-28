package com.chmod777.itantra.rules

import kotlinx.coroutines.delay

/**
 * The rhythm of the light of an SOS alarm, for the screen and the flashlight together. More than about three
 * flashes a second can cause a fit in people with photosensitive epilepsy. This never makes more than two,
 * also when one alarm follows right after another.
 */
class SosLight(private val config: PlanConfig, private val nowMs: () -> Long) {
    private var lastOnMs: Long? = null

    /** Ends dark, however it ends. */
    suspend fun flash(forMs: Long, set: (Boolean) -> Unit) {
        val until = nowMs() + forMs
        try {
            while (nowMs() < until) {
                lastOnMs?.let { delay(it + config.flashOnMs + config.flashOffMs - nowMs()) }
                set(true)
                lastOnMs = nowMs() // After it is on, because a flashlight can take a moment.
                delay(config.flashOnMs)
                set(false)
                delay(config.flashOffMs)
            }
        } finally {
            set(false)
        }
    }
}
