package com.chmod777.itantra.dtn

import com.chmod777.itantra.protocol.BundleSummary
import com.chmod777.itantra.protocol.Priority
import com.chmod777.itantra.protocol.ProtocolConfig

/**
 * Decides whether a message goes on to another phone that is not its receiver. It never
 * touches sockets, crypto, storage or UI.
 *
 * Two rules. **Handing on**: every phone gives a message to [ProtocolConfig.handOnLimit] others, so it also
 * gets through a line of phones that stand still. **Copy budget** (Spray-and-Wait, spec §23, §48): each phone
 * gives half of its copies away and waits for the receiver with the last one. It holds when space is short,
 * for short-lived signals, and on phones with version 1.4 or older.
 *
 * The number of copies in the air means the same for both and stays between 0 and 8: older phones refuse more.
 */
class SprayRouter(private val config: ProtocolConfig) {

    /** Copies not currently promised to an unacknowledged transfer. */
    fun availableTokens(stored: StoredBundle): Int = (stored.copyTokens - (stored.pendingSplit?.tokens ?: 0)).coerceAtLeast(0)

    /** What the inventory says. Other phones ask for a copy only when it is more than 1. */
    fun tokensToOffer(stored: StoredBundle, roomy: Boolean): Int {
        val left = availableTokens(stored)
        return when {
            !mayGoOn(stored, promised = if (stored.pendingSplit == null) 0 else 1) -> left.coerceAtMost(1)
            handsOnFreely(stored, roomy) -> left.coerceAtLeast(FEWEST_COPIES)
            else -> left
        }
    }

    /** Copies to hand to a phone that asked; zero when it gets none. */
    fun tokensToGive(stored: StoredBundle, roomy: Boolean): Int {
        if (stored.pendingSplit != null || !mayGoOn(stored, promised = 0)) return 0
        val half = if (stored.copyTokens > 1) stored.copyTokens / 2 else 0
        return if (handsOnFreely(stored, roomy)) half.coerceAtLeast(FEWEST_COPIES) else half
    }

    /** Receiver side: request a relay copy only when the holder still gives some away. */
    fun shouldRequestRelay(summary: BundleSummary): Boolean = summary.copyTokens > 1

    /** The other phone keeps its copy: this one has handed it on once more. */
    fun afterHandingOn(stored: StoredBundle): StoredBundle = stored.copy(
        copyTokens = (stored.copyTokens - (stored.pendingSplit?.tokens ?: 0)).coerceAtLeast(1),
        pendingSplit = null,
        handedOn = stored.handedOn + 1,
    )

    fun initialTokens(priority: Priority): Int = config.copyBudget(priority)

    /** The next phone would be one hop further, and refuses what is beyond the limit. */
    private fun mayGoOn(stored: StoredBundle, promised: Int) =
        stored.handedOn + promised < config.handOnLimit && stored.hopCount < config.privateHopGuard

    private fun handsOnFreely(stored: StoredBundle, roomy: Boolean) = roomy && stored.bundle.lifetimeMs >= config.handOnMinLifetimeMs

    private companion object {
        /** With two copies an older phone, which halves them, can still hand one on. */
        const val FEWEST_COPIES = 2
    }
}
