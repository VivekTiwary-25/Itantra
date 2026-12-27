package com.chmod777.itantra.rules

/**
 * Phones that connect again and again and never say who they are could take every place that an SOS
 * frees for a helper. One that did so a moment ago gets no second chance to be waited for, and while
 * there are many, nobody can connect to this phone in the seconds in which it calls a helper.
 */
class SilentCallers(private val config: PlanConfig) {
    /** By Bluetooth address, which never leaves this phone and is never logged. */
    private val lastMs = LinkedHashMap<String, Long>()
    private var closedSinceMs: Long? = null
    private var openedAtMs = Long.MIN_VALUE / 2

    @Synchronized
    fun onSilent(address: String, nowMs: Long) {
        lastMs.remove(address)
        if (lastMs.size >= MAX_KEPT) lastMs.remove(lastMs.keys.first())
        lastMs[address] = nowMs
    }

    @Synchronized
    fun onGreeted(address: String) { lastMs.remove(address) }

    @Synchronized
    fun wasSilent(address: String?, nowMs: Long) = lastMs[address]?.let { nowMs - it < config.silentCallerMs } == true

    /** May others connect to this phone now? Never closed for long, because the helper who accepts may have to call back. */
    @Synchronized
    fun doorOpen(callingForOwnSos: Boolean, nowMs: Long): Boolean {
        val since = closedSinceMs
        if (since != null) {
            if (callingForOwnSos && nowMs - since < config.doorClosedMs) return false
            closedSinceMs = null
            openedAtMs = nowMs
            return true
        }
        val many = lastMs.values.count { nowMs - it < config.silentCallerMs } >= config.silentCallersMany
        if (!callingForOwnSos || !many || nowMs - openedAtMs < config.doorOpenMs) return true
        closedSinceMs = nowMs
        return false
    }

    private companion object { const val MAX_KEPT = 200 }
}
