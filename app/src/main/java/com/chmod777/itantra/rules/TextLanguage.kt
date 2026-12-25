package com.chmod777.itantra.rules

/**
 * The language tag that travels with a message, taken from the letters actually in it.
 *
 * The tag picks the voice on the other phone, so a wrong one means the message is read out in the
 * wrong voice or not at all. Nine of the ten languages are told apart by script alone. Hindi and
 * Marathi share one, so for those the language the person was using decides, then common words.
 */
object TextLanguage {
    private val SCRIPTS: List<Pair<IntRange, String>> = listOf(
        0x0980..0x09FF to "bn",
        0x0A80..0x0AFF to "gu",
        0x0B00..0x0B7F to "or",
        0x0B80..0x0BFF to "ta",
        0x0C00..0x0C7F to "te",
        0x0C80..0x0CFF to "kn",
        0x0D00..0x0D7F to "ml",
    )
    private val DEVANAGARI = 0x0900..0x097F

    /** The two dandas live in the Devanagari block but end sentences in several scripts. */
    private val SHARED_MARKS = setOf(0x0964, 0x0965)

    /** Common Marathi words that are not Hindi words. */
    private val MARATHI_WORDS = setOf(
        "आहे", "आहेत", "आहात", "नाही", "मला", "तुला", "आणि", "काय", "कुठे", "झाले", "झाला", "झाली",
        "आम्ही", "तुम्ही", "माझा", "माझी", "माझे", "पाहिजे", "येथे", "इथे", "लवकर", "होते", "करतो", "करते",
    )

    /** [preferred] is the language the person had chosen; it only breaks ties. */
    fun of(text: String, preferred: String): String {
        val counts = HashMap<String, Int>()
        var i = 0
        while (i < text.length) {
            val point = text.codePointAt(i)
            i += Character.charCount(point)
            if (point in SHARED_MARKS) continue
            val language = when {
                point in DEVANAGARI -> "deva"
                point < 0x0250 && Character.isLetter(point) -> "en"
                else -> SCRIPTS.firstOrNull { point in it.first }?.second
            } ?: continue
            counts[language] = (counts[language] ?: 0) + 1
        }
        // An Indian voice can skip a stray English word. The English voice can read no Indian script at all.
        val indian = counts.filterKeys { it != "en" }.maxByOrNull { it.value }?.key
        return when {
            indian == "deva" -> devanagari(text, preferred)
            indian != null -> indian
            counts.containsKey("en") -> "en"
            else -> preferred
        }
    }

    private fun devanagari(text: String, preferred: String): String {
        if (preferred == "hi" || preferred == "mr") return preferred
        val words = text.split(Regex("[^\\u0900-\\u0963\\u0966-\\u097F]+"))
        return if ('ळ' in text || words.any { it in MARATHI_WORDS }) "mr" else "hi"
    }
}
