package com.chmod777.itantra.rules

enum class SignalBand {
    STRONG, MEDIUM, WEAK;

    companion object {
        fun of(dbm: Int, config: PlanConfig) = when {
            dbm >= config.signalStrongDbm -> STRONG
            dbm >= config.signalMediumDbm -> MEDIUM
            else -> WEAK
        }
    }
}

/** What is known about who is helping someone. */
enum class HelpState { NOBODY, OUT_OF_CONTACT, COMING, HERE }

data class SosListItem(
    val id: String,
    val help: HelpState,
    /** How long the current helper has been on the way. Ignored unless [help] is COMING. */
    val comingForMs: Long,
    /** Null when the phone cannot be heard right now; it then counts as weak. */
    val signal: SignalBand?,
    val waitedMs: Long,
)

/**
 * The order of the list a helper sees. People with nobody come first, then signal, and waiting
 * moves everyone up so that nobody sinks for good. What a person said never affects their place.
 */
class SosListOrder(private val config: PlanConfig) {
    fun sort(items: List<SosListItem>): List<SosListItem> =
        items.sortedWith(compareBy<SosListItem> { group(it) }.thenBy { band(it) }.thenByDescending { it.waitedMs }.thenBy { it.id })

    internal fun group(item: SosListItem): Int = when (item.help) {
        HelpState.NOBODY -> 0
        HelpState.OUT_OF_CONTACT -> 1
        HelpState.COMING -> if (item.comingForMs >= config.helperSlowAfterMs) 1 else 2
        HelpState.HERE -> 3
    }

    private fun band(item: SosListItem): Long =
        ((item.signal ?: SignalBand.WEAK).ordinal - item.waitedMs / config.waitPerBandMs).coerceAtLeast(0)
}
