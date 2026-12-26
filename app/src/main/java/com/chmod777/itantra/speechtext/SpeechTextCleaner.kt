package com.chmod777.itantra.speechtext

import java.text.Normalizer

/**
 * What to say. [chunks] are spoken one after another with a short pause between them.
 * [unspoken] lists whatever the voice has no sound for, so the app can show it instead of losing it silently.
 */
class SpokenText(val chunks: List<String>, val unspoken: List<String>) {
    /** One chunk as the one-character tokens these voices read (sherpa-onnx `GenerationConfig.tokens`). */
    fun tokens(chunk: Int): Array<Array<String>> = arrayOf(chunks[chunk].map { it.toString() }.toTypedArray())
}

/**
 * Turns a typed or received message into the exact characters a voice can read: numbers, times, money, phone numbers,
 * Latin letters and symbols become words in the voice's language. No digit and no letter is ever dropped without a trace.
 *
 * [vocabulary] is every one-character token of the voice's tokens.txt, see [vocabularyOf].
 */
class SpeechTextCleaner(language: String, private val vocabulary: Set<Char>, lexicon: LatinLexicon = LatinLexicon.EMPTY, private val longestChunk: Int = 250) {
    private val words = SpokenWordTables.all[language]
    private val latin = words?.let { LatinReader(it, lexicon) }
    private val numbers = if (words != null) IndianNumberReader(words) else EnglishNumberReader()
    private val folder = words?.let { ScriptFolder(it, vocabulary) }

    init {
        require(words != null || language == "en") { "no spoken words for '$language'" }
    }

    fun clean(raw: String): SpokenText {
        val lost = ArrayList<String>()
        var t = joinLines(tidy(raw))
        t = webMarks(t)
        t = numbers.read(t)
        t = symbols(t)
        t = if (words != null) folder!!.fold(Normalizer.normalize(latin!!.read(t), Normalizer.Form.NFC)) else EnglishReader.read(t)
        t = fit(t, lost)
        return SpokenText(SpeechChunks.split(t, longestChunk), lost)
    }

    /** One spelling for every way of typing the same thing. */
    private fun tidy(raw: String): String {
        var t = raw
        if (words?.code == "mr") t = t.replace("\u0930\u094D\u200D", "\u0931\u094D")
        if (words?.code == "bn") t = t.replace("\u09A4\u09CD\u200D", "\u09CE")
        if (words?.code == "ml") for ((old, chillu) in OLD_CHILLU) t = t.replace(old + "\u0D4D\u200D", chillu)
        val out = StringBuilder(t.length)
        for (c in Normalizer.normalize(t, Normalizer.Form.NFC)) {
            val digit = if (c.isDigit()) Character.digit(c, 10) else -1
            when {
                digit >= 0 -> out.append('0' + digit)
                c in '\uFF01'..'\uFF5E' -> out.append(c - 0xFEE0)
                c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF' || c in '\uFE00'..'\uFE0F' || c == '\u20E3' -> Unit
                c in "\u2018\u2019\u02BC" && words == null -> out.append('\'')
                c == '\t' || c == '\u00A0' || c == '\u202F' || c == '\u2009' -> out.append(' ')
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** Every line of a message is its own sentence. */
    private fun joinLines(text: String): String {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.withIndex().joinToString(" ") { (i, line) ->
            if (i < lines.lastIndex && (line.last().isDigit() || line.last().isSpokenChar())) "$line." else line
        }
    }

    /** Dots and at signs inside addresses are said; a full stop with no space after it is still a full stop. */
    private fun webMarks(text: String): String {
        val at = words?.at ?: "at"
        val dot = words?.dot ?: "dot"
        var t = Regex("(?i)https?://").replace(text, "")
        t = Regex("(?i)\\b[a-z][a-z0-9-]*(?:\\.[a-z0-9-]+)*\\.(?:com|in|org|net|gov|nic|edu|co|info|app)\\b").replace(t) { it.value.replace(".", " $dot ") }
        t = Regex("(?<=[a-z\\p{M}])\\.(?=[A-Z])").replace(t, ". ")
        return t.replace("@", " $at ")
    }

    private fun symbols(text: String): String {
        val w = words
        return text.replace("&", " ${w?.and ?: "and"} ").replace("+", " ${w?.plus ?: "plus"} ")
            .replace("%", " ${w?.percent ?: "percent"} ").replace("\u00B0", " ${w?.degree ?: "degrees"} ")
            .replace("\u20B9", " ${w?.rupees ?: "rupees"} ").replace("$", " ${w?.dollars ?: "dollars"} ")
            .replace("\u00D7", " ${w?.by ?: "by"} ").replace("\u2026", ".").replace(Regex("[/_*#~|\\\\<>=^`\u2022]+"), " ")
    }

    /** Keeps what the voice knows, turns other pauses into a pause it knows, and reports the rest. */
    private fun fit(text: String, lost: MutableList<String>): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val c = text[i]
            when {
                Character.charCount(cp) == 1 && c in vocabulary -> out.append(c)
                c in "\u0964\u0965" -> out.append(if ('\u0964' in vocabulary) '\u0964' else '.')
                c in ":;" -> out.append(',')
                c in "\u2013\u2014-()[]{}" -> out.append(' ')
                c.isWhitespace() || c in "\"\u201C\u201D\u2018\u2019'\u00AB\u00BB?!.," -> out.append(' ')
                Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.OTHER_SYMBOL.toInt() -> {
                    // A run of unknown letters is reported as one word.
                    val end = (i until text.length step 1).firstOrNull { it > i && !(text[it].isSpokenChar() || text[it].isSurrogate()) || it > i && text[it] in vocabulary } ?: text.length
                    lost += text.substring(i, maxOf(end, i + Character.charCount(cp)))
                    out.append(' ')
                    i = maxOf(end, i + Character.charCount(cp))
                    continue
                }
                else -> out.append(' ')
            }
            i += Character.charCount(cp)
        }
        return out.toString().replace(Regex("\\s+"), " ").replace(Regex(" (?=[,.?!;:\u0964])"), "").replace(Regex("([,.])[,.]+"), "$1").trim(' ', ',')
    }

    companion object {
        private val OLD_CHILLU = mapOf("\u0D23" to "\u0D7A", "\u0D28" to "\u0D7B", "\u0D30" to "\u0D7C", "\u0D32" to "\u0D7D", "\u0D33" to "\u0D7E", "\u0D15" to "\u0D7F")

        /** The one-character tokens of a voice's tokens.txt. The space token is written as a line with only its number. */
        fun vocabularyOf(tokensTxt: Sequence<String>): Set<Char> = tokensTxt.mapNotNullTo(HashSet()) { line ->
            val cut = line.lastIndexOf(' ')
            when {
                line.isBlank() -> null
                cut <= 0 -> ' '
                cut == 1 -> line[0]
                else -> null
            }
        }
    }
}
