package com.chmod777.itantra.rules

/** Highest first. A real phone call is above all of these and silences them all. */
enum class SoundKind { OWN_SOS, RESPONDER_ALARM, PRIORITY_RING, SPEECH, CHIME, PREVIEW }

/**
 * One sound at a time, and the higher one wins. Whatever loses still vibrates and shows its card,
 * and is offered again later if the user has not seen it.
 */
class SoundArbiter(private val config: PlanConfig) {
    data class Request(val id: String, val kind: SoundKind, val sinceMs: Long)

    data class Phone(val inCall: Boolean, val dictatingSinceMs: Long?)

    /** The request that may sound now, or null for silence. Equal kinds go to the older request. */
    fun winner(waiting: Collection<Request>, phone: Phone, nowMs: Long): Request? {
        if (phone.inCall) return null
        val allowed = if (phone.dictatingSinceMs == null) waiting else waiting.filter {
            it.kind == SoundKind.RESPONDER_ALARM && nowMs - it.sinceMs >= config.dictationHoldMs
        }
        return allowed.minWithOrNull(compareBy<Request> { it.kind.ordinal }.thenBy { it.sinceMs }.thenBy { it.id })
    }
}
