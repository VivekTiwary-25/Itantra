package com.chmod777.itantra.speechtext

/** Cuts text into pieces short enough to speak one at a time, so the first words are heard early. */
internal object SpeechChunks {
    private val sentenceEnd = Regex("(?<=[\u0964?!.])\\s+")

    fun split(text: String, longest: Int): List<String> {
        val out = ArrayList<String>()
        for (sentence in text.split(sentenceEnd)) {
            var rest = sentence.trim()
            while (rest.length > longest) {
                val comma = rest.lastIndexOf(',', longest - 1) + 1
                val space = rest.lastIndexOf(' ', longest - 1)
                var cut = if (comma > 0) comma else space
                if (cut <= 0) {
                    cut = longest
                    // Never inside a letter: not before a vowel sign, not after a joiner.
                    while (cut > 1 && (!rest[cut].isLetter() && rest[cut].isSpokenChar() || !rest[cut - 1].isLetter() && rest[cut].isLetter())) cut--
                }
                out += rest.substring(0, cut).trim()
                rest = rest.substring(cut).trim()
            }
            out += rest
        }
        return out.filter { piece -> piece.any { it.isLetter() } }
    }
}
