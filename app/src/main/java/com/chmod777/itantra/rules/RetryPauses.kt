package com.chmod777.itantra.rules

/**
 * Something that Android refused to start is tried again after a pause that grows, one try at a time.
 * Not when the phone cannot do it at all, and never after [stop].
 */
class RetryPauses(private val pausesMs: List<Long>) {
    private var failures = 0
    private var dueAtMs = Long.MIN_VALUE
    private var trying = false
    private var hopeless = false
    private var stopped = false

    /** True: try it now, and say afterwards whether it [worked] or [failed]. Until then nobody else gets a yes. */
    @Synchronized
    fun begin(nowMs: Long): Boolean {
        if (stopped || hopeless || trying || nowMs < dueAtMs) return false
        trying = true
        return true
    }

    /** [forGood]: this phone cannot do it, so trying again is no use. */
    @Synchronized
    fun failed(nowMs: Long, forGood: Boolean = false) {
        trying = false
        hopeless = forGood
        dueAtMs = nowMs + pausesMs[failures.coerceAtMost(pausesMs.lastIndex)]
        failures++
    }

    @Synchronized
    fun worked() {
        trying = false
        hopeless = false
        failures = 0
        dueAtMs = Long.MIN_VALUE
    }

    @Synchronized
    fun stop() { stopped = true }
}
