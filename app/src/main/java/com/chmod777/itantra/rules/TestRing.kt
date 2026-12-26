package com.chmod777.itantra.rules

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The "Test ring" button: a countdown the user can see, then the real ring, then ready again. It
 * runs outside the screen, so that locking the phone in the middle changes nothing.
 */
class TestRing(
    private val config: PlanConfig,
    private val ring: () -> Unit,
    /** False once the user stopped it. */
    private val isRinging: () -> Boolean,
    private val stop: () -> Unit,
) {
    sealed interface Step {
        data object Ready : Step
        /** Rings in [seconds]. */
        data class Counting(val seconds: Int) : Step
        data object Ringing : Step
    }

    private val mutable = MutableStateFlow<Step>(Step.Ready)
    val step: StateFlow<Step> = mutable

    /** Does nothing while a test is already going on. Returns when the button may be used again. */
    suspend fun run() {
        if (!mutable.compareAndSet(Step.Ready, Step.Counting(config.testRingCountdown))) return
        try {
            for (left in config.testRingCountdown downTo 1) {
                mutable.value = Step.Counting(left)
                delay(1_000)
            }
            mutable.value = Step.Ringing
            ring()
            var rung = 0L
            while (rung < config.testRingForMs && isRinging()) {
                delay(CHECK_MS)
                rung += CHECK_MS
            }
        } finally {
            stop()
            mutable.value = Step.Ready
        }
    }

    private companion object { const val CHECK_MS = 250L }
}
