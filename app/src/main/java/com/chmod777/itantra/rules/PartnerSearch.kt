package com.chmod777.itantra.rules

/**
 * While someone is being called and nobody knows yet which phone is theirs, the phones nearby are
 * visited one after the other, the strongest signal first. The call itself reaches the right one,
 * because only that one can read it.
 */
class PartnerSearch(private val config: PlanConfig) {
    /** Who was asked for a visit, and since when. */
    private val visits = LinkedHashMap<String, Long>()

    /** [heard]: phones in reach that are not connected, with their signal. Returns the ones to connect to now. */
    fun next(heard: Map<String, Int?>, nowMs: Long): Set<String> {
        fun running() = visits.filter { (id, since) -> id in heard && nowMs - since < config.partnerVisitMs }.keys
        if (heard.keys.all { it in visits } && running().isEmpty()) visits.clear()
        val free = config.partnerVisits - running().size
        heard.entries.filter { it.key !in visits }.sortedByDescending { it.value ?: -200 }.take(free.coerceAtLeast(0)).forEach { visits[it.key] = nowMs }
        return running().toSet()
    }

    fun stop() = visits.clear()
}
