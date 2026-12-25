package com.chmod777.itantra.rules

import java.text.Normalizer

/**
 * Whether a message sounds serious, by a list of words and phrases per language. It runs on the
 * receiving phone, only for contacts the user switched it on for, and can only make a message louder.
 *
 * A list is a text file, so that anyone can improve it. `[strong]`: one is enough. `[weak]`: two are
 * needed. `[calm]`: films, practice and the past; with one of these, twice as much is needed.
 * A star at the end of a word also accepts any ending, as in "hospital*".
 */
class SeriousWords private constructor(private val strong: List<Phrase>, private val weak: List<Phrase>, private val calm: List<Phrase>) {
    private class Phrase(text: String) {
        val words = text.split(' ').map { it.trimEnd('*') to it.endsWith('*') }
        val key = words.joinToString(" ") { it.first }
    }

    fun isSerious(text: String): Boolean {
        val words = clean(text).split(' ').filter { it.isNotEmpty() }
        val used = BooleanArray(words.size)
        // Strong ones first, and each word of the message counts once: "ambulance" is not two hints.
        val score = 2 * count(strong, words, used) + count(weak, words, used)
        return score >= if (count(calm, words, BooleanArray(words.size)) > 0) 4 else 2
    }

    private fun count(phrases: List<Phrase>, words: List<String>, used: BooleanArray): Int = phrases.count { phrase ->
        val n = phrase.words.size
        val at = (0..words.size - n).firstOrNull { i -> (0 until n).all { !used[i + it] && same(words[i + it], phrase.words[it]) } }
        if (at != null) for (i in at until at + n) used[i] = true
        at != null
    }

    private fun same(heard: String, wanted: Pair<String, Boolean>): Boolean {
        val (word, anyEnding) = wanted
        if (heard == word || (anyEnding && heard.startsWith(word))) return true
        if (word.length < FUZZY_FROM) return false
        val start = if (anyEnding && heard.length > word.length) heard.take(word.length) else heard
        // The first letter has to be right. Most words that differ in it are simply other words.
        return start.first() == word.first() && oneLetterApart(start, word)
    }

    companion object {
        private const val FUZZY_FROM = 5

        /** Reads one or more lists as if they were one. */
        fun of(vararg lists: String): SeriousWords {
            val parts = HashMap<String, LinkedHashMap<String, Phrase>>()
            for (list in lists) {
                var part = ""
                list.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
                    if (line.startsWith("[")) part = line.trim('[', ']')
                    else line.split(',').map { clean(it, keepStar = true) }.filter { it.isNotEmpty() }.forEach { text ->
                        Phrase(text).let { parts.getOrPut(part) { LinkedHashMap() }.putIfAbsent(it.key, it) }
                    }
                }
            }
            fun part(name: String) = parts[name]?.values.orEmpty().sortedByDescending { it.words.size }
            return SeriousWords(part("strong"), part("weak"), part("calm"))
        }

        /** The same for the list and the message: one spelling of each letter, no marks between words, no invisible joiners. */
        private fun clean(text: String, keepStar: Boolean = false): String {
            val out = StringBuilder()
            for (c in Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()) when {
                c.category == CharCategory.FORMAT || c == '\'' || c == '’' -> Unit
                c.isLetterOrDigit() || c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.COMBINING_SPACING_MARK || (keepStar && c == '*') -> out.append(c)
                else -> out.append(' ')
            }
            return oneSpelling(out).trim().replace(Regex(" +"), " ")
        }

        /**
         * The Indian scripts lie in blocks of 128 with the same letter at the same place in each. The
         * nasal before a consonant can be written as a letter or as a dot, and the dot below is often left out.
         */
        private fun oneSpelling(text: CharSequence): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                val place = if (c in '\u0900'..'\u0D7F') c.code and 0x7F else -1
                val dot = (c.code and 0x7F.inv() or 0x02).toChar()
                when {
                    place == 0x3C -> Unit
                    place == 0x01 -> out.append(dot)
                    place in NASALS && i + 2 < text.length && text[i + 1].code == (c.code and 0x7F.inv() or 0x4D) && text[i + 2] != ' ' -> { out.append(dot); i++ }
                    else -> out.append(c)
                }
                i++
            }
            return out.toString()
        }

        private val NASALS = setOf(0x19, 0x1E, 0x23, 0x28, 0x2E)

        private fun oneLetterApart(a: String, b: String): Boolean {
            val (short, long) = if (a.length <= b.length) a to b else b to a
            if (long.length - short.length > 1) return false
            var i = 0
            while (i < short.length && short[i] == long[i]) i++
            return if (short.length == long.length) short.substring(i + 1) == long.substring(i + 1) else short.substring(i) == long.substring(i + 1)
        }
    }
}
