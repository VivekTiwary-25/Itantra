package com.chmod777.itantra.rules

/** What the user picked for other people's SOS. */
enum class SosReceiving { OFF, NORMAL, FIRST_RESPONDER }

/** A phone in range that could be asked. [signalDbm] is null until it has been heard often enough. */
data class AskCandidate(
    val key: String,
    val receiving: SosReceiving,
    val hasOwnSos: Boolean,
    val signalDbm: Int?,
)

/** Who is asked to help, and when. Nobody is asked twice for the same SOS. */
class AskSchedule(private val config: PlanConfig) {
    /** How many normal phones may have been asked in total by this time. */
    fun normalLimitAt(askingForMs: Long): Int = when {
        askingForMs < config.askWiderAtMs -> config.askFirstNormal
        askingForMs < config.askMoreAtMs -> config.askWiderNormal
        else -> config.askWiderNormal + config.askMoreNormal * (1 + ((askingForMs - config.askMoreAtMs) / config.askMoreEveryMs).toInt())
    }

    /**
     * The phones to ask now. [normalAsked] counts normal phones already asked for this SOS and
     * [alreadyAsked] holds every phone asked, of either kind. When to stop asking is the caller's
     * decision, because a helper dropping out starts that time again but not the count.
     */
    fun next(askingForMs: Long, inRange: List<AskCandidate>, alreadyAsked: Set<String>, normalAsked: Int): List<AskCandidate> {
        if (askingForMs < 0) return emptyList()
        val free = inRange.filter { it.receiving != SosReceiving.OFF && !it.hasOwnSos && it.key !in alreadyAsked }.distinctBy { it.key }
        val responders = free.filter { it.receiving == SosReceiving.FIRST_RESPONDER }
        val nearest = free.filter { it.receiving == SosReceiving.NORMAL }.sortedByDescending { it.signalDbm ?: Int.MIN_VALUE }
        return responders + nearest.take((normalLimitAt(askingForMs) - normalAsked).coerceAtLeast(0))
    }

    /**
     * The order in which phones that still have to be reached get a connection: responders and normal
     * phones in turn, and responders drawn by lot, so that faked signals cannot keep the real ones out.
     */
    fun mix(toReach: List<AskCandidate>): List<AskCandidate> {
        val (responders, normal) = toReach.partition { it.receiving == SosReceiving.FIRST_RESPONDER }
        val drawn = responders.shuffled()
        return (0 until maxOf(drawn.size, normal.size)).flatMap { listOfNotNull(drawn.getOrNull(it), normal.getOrNull(it)) }
    }
}
