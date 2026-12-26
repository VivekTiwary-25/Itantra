package com.chmod777.itantra.speechtext

/** Initials and shouting in English text: SOS -> "S O S", HELP -> "help". Spellings follow indic-tiny-tts (MIT). */
internal object EnglishReader {
    private val asWord = ("AIDS NASA ISRO NATO COVID UNICEF UNESCO PIN SIM PAN THE AND OF TO IN ON AT BY FOR FROM WITH INTO IS ARE WAS WERE BE HAS " +
        "HAVE HAD WILL NOT NO YES YOU YOUR MY ME WE OUR HE SHE HIS HER THEY THEM THIS THAT WHAT WHY HOW WHEN WHERE ALL ANY SOME ONE TWO " +
        "NEW NOW HELP STOP FIRE FLOOD WATER FOOD SAFE GO RUN COME SEND NEAR ROAD HOUSE CHILD NEED PLEASE HERE THERE URGENT OPEN ALERT").split(" ").toSet()

    /** The voice says these letters more clearly as words. */
    private val letterNames = mapOf('W' to "doubleyou", 'U' to "you", 'Y' to "why", 'Q' to "cue")
    private val titles = mapOf("Dr." to "Doctor", "Mr." to "Mister", "Mrs." to "Missus", "Govt." to "Government", "Smt." to "Shrimati", "No." to "number")

    fun read(text: String): String {
        var t = text
        for ((short, full) in titles) t = t.replace(Regex("\\b" + Regex.escape(short) + "(?=\\s*\\S)"), full)
        t = Regex("\\b(?:[A-Za-z]\\.){2,}").replace(t) { m -> spell(m.value.filter { it.isLetter() }.uppercase()) }
        return Regex("(?<![A-Za-z'])[A-Z]{2,}(?![A-Za-z])").replace(t) { m ->
            val word = m.value
            when {
                word in asWord || word.length > 5 && word.any { it in "AEIOUY" } -> word.lowercase()
                else -> spell(word)
            }
        }
    }

    private fun spell(letters: String) = letters.map { letterNames[it] ?: it.toString() }.joinToString(" ")
}
