package speech

/**
 * "Hold to talk" has no time limit, but the speech models have one, and beyond it nothing at all is heard. So a long
 * recording is heard in pieces, each cut where the speaker is quietest.
 */
object LongSound {
    /** The English model takes 80 seconds. */
    const val LONGEST_S = 60
    private const val SHORTEST_S = 30
    private const val LAST_S = 5
    private const val QUIET_MS = 200

    fun pieces(samples: FloatArray, rate: Int): List<IntRange> {
        val pieces = ArrayList<IntRange>()
        var from = 0
        while (samples.size - from > LONGEST_S * rate) {
            val latest = minOf(from + LONGEST_S * rate, samples.size - LAST_S * rate)
            val cut = quietest(samples, from + SHORTEST_S * rate, latest, rate * QUIET_MS / 1000)
            pieces += from until cut
            from = cut
        }
        if (from < samples.size) pieces += from until samples.size
        return pieces
    }

    /** The middle of the quietest [width] samples between [from] and [to]. */
    internal fun quietest(samples: FloatArray, from: Int, to: Int, width: Int): Int {
        var best = to
        var least = Double.MAX_VALUE
        var at = from
        while (at + width <= to) {
            var sum = 0.0
            for (i in at until at + width) sum += samples[i] * samples[i]
            if (sum < least) { least = sum; best = at + width / 2 }
            at += width / 2
        }
        return best
    }
}
