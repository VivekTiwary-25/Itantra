package com.chmod777.itantra.rules

/** What the user picked for other people's SOS. */
enum class SosReceiving { OFF, NORMAL, FIRST_RESPONDER }

/** A phone in range that could be asked. [signalDbm] is null until it has been heard often enough. */
data class AskCandidate(
    val key: String,
    val receiving: SosReceiving,
    val hasOwnSos: Boolean,
    val signalDbm: Int?,
    /** There is an encrypted connection to it. A phone that is only heard may not exist at all. */
    val connected: Boolean = false,
    /** Connected and able to help as far as it said itself, but a signal in its name says it is off or in need. */
    val doubtful: Boolean = false,
    /** The last connection to it ended without a word. It is tried after all the others. */
    val silent: Boolean = false,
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
     * [alreadyAsked] holds every phone asked, of either kind. [normalReal] leaves out those of
     * [normalAsked] that have not turned into a real connection in time: made-up signals may use up
     * the turns of phones that are only heard, but not those of connected ones. When to stop asking is
     * the caller's decision, because a helper dropping out starts that time again but not the count.
     */
    fun next(askingForMs: Long, inRange: List<AskCandidate>, alreadyAsked: Set<String>, normalAsked: Int, normalReal: Int = normalAsked): List<AskCandidate> {
        if (askingForMs < 0) return emptyList()
        val free = inRange.filter { it.receiving != SosReceiving.OFF && !it.hasOwnSos && it.key !in alreadyAsked }.distinctBy { it.key }
        val (doubtful, sure) = free.partition { it.doubtful }
        val responders = sure.filter { it.receiving == SosReceiving.FIRST_RESPONDER }
        val limit = normalLimitAt(askingForMs)
        var all = normalAsked
        var real = normalReal
        val nearest = sure.filter { it.receiving == SosReceiving.NORMAL }.sortedWith(compareBy<AskCandidate> { it.silent }.thenByDescending { it.signalDbm ?: Int.MIN_VALUE }).filter {
            ((if (it.connected) real else all) < limit).also { yes -> if (yes) { all++; real++ } }
        }
        // They cost nobody's turn. If the signal was right, their phone simply does not show it.
        return responders + nearest + if (askingForMs >= config.askWiderAtMs) doubtful else emptyList()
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
