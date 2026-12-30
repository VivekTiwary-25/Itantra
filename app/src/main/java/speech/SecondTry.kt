package speech

import kotlin.math.sqrt

/**
 * The Indian model sometimes misses the start of a recording and then stays silent to its end. Heard again in two halves, most
 * of these recordings give their text. Make one of these for every recording: it allows one second try and no more.
 */
class SecondTry(private val language: String, private val rate: Int, private val nowMs: () -> Long) {
    /** A piece gave no text. Whether it was worth a second try is in [tried]. */
    var silent = false
        private set
    var tried = false
        private set
    var success = false
        private set
    /** What the second try cost, on top of the first. */
    var tookMs = 0L
        private set

    fun hear(sound: FloatArray, listen: (FloatArray) -> String): String {
        val text = listen(sound)
        if (text.isNotBlank() || language == "en" || tried) return text
        silent = true
        val startedMs = nowMs()
        // Checked first: in noise the model could find words that nobody said.
        tried = sound.size >= rate * SHORTEST_MS / 1000 && hasSpeech(sound, rate)
        val again = if (tried) {
            val middle = cut(sound, rate)
            listOf(listen(sound.copyOfRange(0, middle)), listen(sound.copyOfRange(middle, sound.size))).filter { it.isNotBlank() }.joinToString(" ") { it.trim() }
        } else ""
        success = again.isNotEmpty()
        tookMs += nowMs() - startedMs
        return again
    }

    companion object {
        private const val SHORTEST_MS = 1_200
        private const val SHORTEST_HALF_MS = 500
        /** The pause between two words is short. */
        private const val PAUSE_MS = 100

        private const val FRAME_MS = 32
        /** Loudness as in 16 bit sound. Below this it is an empty room, or nothing at all. */
        private const val QUIETEST = 100.0
        private const val OVER_NOISE = 3
        /** About 1.5 seconds, and how much of it must be loud. A knock with its echo is shorter. */
        private const val WINDOW = 47
        private const val LEAST_LOUD = 12
        /** Speech gets louder and softer with every syllable, within a tenth of a second. Hiss and hum do not. */
        private const val SYLLABLE = 3
        private const val CHANGE = 1.5

        /** Where to cut in two: the quietest place in the middle half. */
        internal fun cut(sound: FloatArray, rate: Int): Int {
            val from = maxOf(sound.size / 4, rate * SHORTEST_HALF_MS / 1000)
            return LongSound.quietest(sound, from, sound.size - from, rate * PAUSE_MS / 1000)
        }

        /**
         * Whether someone clearly speaks in it. It looks at the whole sound at once, so a recording may also start in the middle
         * of a word: the noise of the room is what is heard in the quietest tenth.
         */
        fun hasSpeech(sound: FloatArray, rate: Int): Boolean {
            val size = rate * FRAME_MS / 1000
            if (size == 0 || sound.size / size < LEAST_LOUD) return false
            val level = DoubleArray(sound.size / size) { loudness(sound, it * size, size) }
            val least = maxOf(QUIETEST, level.sortedArray()[level.size / 10] * OVER_NOISE)
            fun isLoud(at: Int) = level[at] > least
            fun moves(at: Int) = isLoud(at) && at >= SYLLABLE && (level[at] > level[at - SYLLABLE] * CHANGE || level[at] * CHANGE < level[at - SYLLABLE])
            var loud = 0
            var moving = 0
            for (i in level.indices) {
                if (isLoud(i)) loud++
                if (moves(i)) moving++
                if (i >= WINDOW) {
                    if (isLoud(i - WINDOW)) loud--
                    if (moves(i - WINDOW)) moving--
                }
                // Two fifths: more than the moment at which a steady noise begins.
                if (loud >= LEAST_LOUD && moving * 5 >= loud * 2) return true
            }
            return false
        }

        private fun loudness(sound: FloatArray, from: Int, size: Int): Double {
            var sum = 0.0
            var squares = 0.0
            for (i in from until from + size) {
                sum += sound[i]
                squares += sound[i].toDouble() * sound[i]
            }
            // Without the mean: some microphones give a constant offset.
            val mean = sum / size
            return sqrt((squares / size - mean * mean).coerceAtLeast(0.0)) * 32_768
        }
    }
}
