package com.chmod777.itantra.rules

/**
 * One open connection. [sos] means it serves someone's SOS, [keep] that it may never be dropped.
 * [greeting]: the handshake is still running, so nobody knows yet who it is.
 */
data class LinkSlot(val id: String, val sos: Boolean, val keep: Boolean, val openForMs: Long, val greeting: Boolean = false)

/** Who gets one of the few Bluetooth connections. SOS always finds a place. */
class LinkSlots(private val config: PlanConfig) {
    sealed interface Decision {
        data object Open : Decision
        /** Close [id] first. */
        data class OpenAfterDropping(val id: String) : Decision
        data object Wait : Decision
    }

    /** As far as this phone knows. Other Bluetooth devices need room too, see [LinkRoom]. */
    @Volatile var places = config.maxLinks

    /** This phone's own user needs help, or is on the way to someone. */
    @Volatile var ownSos = false

    /** With little room, a phone that only stands by still passes on messages: an SOS takes that place when it needs it. */
    private fun ordinaryPlaces(sosNearby: Boolean) =
        if (sosNearby) (places - config.linksForSosNearby).coerceAtLeast(if (ownSos || places < 2) 0 else 1) else (places - config.linksKeptFree).coerceAtLeast(1)

    private fun mayGo(slot: LinkSlot) = !slot.keep && !(slot.greeting && slot.openForMs < config.helloMs)

    /** [places]: fewer than usual when Android has just refused one more. */
    fun forSos(open: List<LinkSlot>, places: Int = this.places): Decision {
        // With little room one place stays free, or the helper who accepts cannot come back to say so.
        val filled = if (places < config.maxLinks) (places - 1).coerceAtLeast(1) else places
        if (open.size < filled) return Decision.Open
        // Whoever has not said who it is by now is no use to an SOS, even if this phone had picked it.
        val silent = open.filter { it.greeting && mayGo(it) }.maxByOrNull { it.openForMs }
        val ordinary = open.filter { !it.sos && mayGo(it) }.maxByOrNull { it.openForMs }
        // A phone that has been asked keeps the request on its screen, so its connection can go.
        val asked = open.filter { it.sos && mayGo(it) && it.openForMs >= config.sosVisitMs }.maxByOrNull { it.openForMs }
        return (silent ?: ordinary ?: asked)?.let { Decision.OpenAfterDropping(it.id) } ?: if (open.size < places) Decision.Open else Decision.Wait
    }

    fun forMessages(open: List<LinkSlot>, sosNearby: Boolean): Decision =
        if (open.size < places && open.count { !it.sos } < ordinaryPlaces(sosNearby)) Decision.Open else Decision.Wait

    /**
     * Connections to end now. Other phones connect to this one without asking, so the free places
     * are won back here. With [othersWaiting] a long visit also ends, or in a crowd the same few
     * phones would stay connected for ever and a message would never leave their circle.
     * [sosWaiting]: someone with an SOS is near and has not been connected yet. The requests that
     * are here already stay on the screen without a connection.
     */
    fun toDrop(open: List<LinkSlot>, sosNearby: Boolean, othersWaiting: Boolean, sosWaiting: Boolean = false): List<String> {
        if (sosWaiting && open.size >= places) (forSos(open) as? Decision.OpenAfterDropping)?.let { return listOf(it.id) }
        val ordinary = open.filter { !it.sos && mayGo(it) }.sortedByDescending { it.openForMs }
        val tooMany = (open.count { !it.sos } - ordinaryPlaces(sosNearby)).coerceAtLeast(0)
        // The helper who accepted may be waiting outside for one of very few places.
        val visitMs = if (ownSos && places < config.maxLinks) config.helloMs else config.shortVisitMs
        val over = ordinary.filter { it.openForMs >= visitMs }.take(tooMany)
        if (over.isNotEmpty() || !othersWaiting) return over.map { it.id }
        val full = open.count { !it.sos } >= ordinaryPlaces(sosNearby)
        return if (full) ordinary.filter { it.openForMs >= config.longVisitMs }.take(1).map { it.id } else emptyList()
    }

    companion object {
        /** In which order an SOS tries the phones around it. */
        fun sosOrder(ids: List<String>, neverAnswered: Set<String>, lastVisitMs: Map<String, Long>): List<String> =
            ids.sortedWith(compareBy({ it in neverAnswered }, { lastVisitMs[it] ?: Long.MIN_VALUE }))
    }
}

enum class Pace { FAST, MEDIUM, SLOW }

data class RadioPace(val signal: Pace, val listen: Pace) {
    companion object {
        /**
         * How often this phone signals and how hard it listens. The phone with the SOS does the
         * searching, so everyone else can save battery and still be found within a second or two.
         */
        fun of(ownSos: Boolean, helping: Boolean, firstResponder: Boolean, phonesHeard: Int, busy: Boolean, config: PlanConfig): RadioPace {
            val crowd = phonesHeard > config.crowdAbove
            val signal = when {
                crowd -> if (ownSos || firstResponder) Pace.MEDIUM else Pace.SLOW
                ownSos || helping -> Pace.FAST
                else -> Pace.MEDIUM
            }
            val listen = when {
                ownSos || helping -> Pace.FAST
                busy -> Pace.MEDIUM
                else -> Pace.SLOW
            }
            return RadioPace(signal, listen)
        }
    }
}
