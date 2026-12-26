package com.chmod777.itantra.speechtext

/**
 * Reads Latin letters inside Indian-script text in that script, so an English word is heard instead of vanishing.
 * Order: known word (the lexicon), spelled-out capitals (SOS -> ess o ess), then spelling rules for anything else.
 * The rules follow the MIT transliterator of indic-tiny-tts ((c) 2026 Sulabh Katiyar).
 */
internal class LatinReader(private val w: SpokenWords, private val lexicon: LatinLexicon) {
    private val shift = w.block - 0x900

    fun read(text: String): String {
        val words = RUN.findAll(text).map { it.value }.toList()
        // Someone typing everything in capitals means words, not initials.
        val shouting = words.count { it.length > 1 && it == it.uppercase() } >= 3 && words.none { it != it.uppercase() }
        return RUN.replace(text) { m ->
            val before = text.getOrNull(m.range.first - 1)
            val after = text.getOrNull(m.range.last + 1)
            // A native case ending stays attached to the word it belongs to; a native word before it does not.
            (if (before != null && before.isSpokenChar()) " " else "") + word(m.value, shouting) +
                (if (after != null && after.isDigit()) " " else "")
        }
    }

    fun letters(word: String) = word.lowercase().filter { it in 'a'..'z' }.map { w.letters[it - 'a'] }.joinToString(" ")

    private fun word(run: String, shouting: Boolean): String {
        val low = run.lowercase()
        val bare = low.replace("'", "")
        val capitals = run.length in 2..5 && run == run.uppercase()
        if (bare.length == 1) return letters(bare)
        if (capitals && (bare in INITIALS || !shouting && bare !in CAPITAL_WORDS)) return letters(bare)
        lexicon.word(low)?.let { return it }
        lexicon.word(bare)?.let { return it }
        if (lexicon.isInitials(bare) || bare.none { it in "aeiouy" }) return letters(bare)
        return bySound(bare)
    }

    private class Sound(val vowel: Boolean, val id: String)

    internal fun bySound(word: String): String = render(parse(word))

    private fun parse(word: String): List<Sound> {
        val s = StringBuilder()
        for (c in word) if (s.isEmpty() || c != s.last() || c in "aeiou") s.append(c)
        val t = s.toString().replace("tion", "shan")
        val out = ArrayList<Sound>()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c in "aeiou") {
                val pair = VOWEL_PAIRS.firstOrNull { t.startsWith(it.first, i) }
                if (pair != null) {
                    out += Sound(true, pair.second); i += 2
                } else if (t.startsWith("ay", i) && (i + 2 == t.length || t[i + 2] !in "aeiou")) {
                    out += Sound(true, "e"); i += 2
                } else {
                    out += Sound(true, c.toString()); i++
                }
                continue
            }
            if (c == 'y') {
                val afterConsonant = out.lastOrNull()?.vowel == false
                val beforeVowel = i + 1 < t.length && t[i + 1] in "aeiou"
                out += if (!beforeVowel && (afterConsonant || out.isEmpty())) Sound(true, if (i + 1 == t.length) "ii" else "i") else Sound(false, "y")
                i++
                continue
            }
            val pair = CONSONANT_PAIRS.firstOrNull { t.startsWith(it, i) }
            if (pair != null) {
                out += Sound(false, if (pair == "ck") "k" else pair); i += pair.length
                continue
            }
            when (c) {
                'x' -> { out += Sound(false, "k"); out += Sound(false, "s") }
                'c' -> out += Sound(false, if (t.getOrNull(i + 1) in setOf('e', 'i', 'y')) "s" else "k")
                'q' -> out += Sound(false, "k")
                in 'a'..'z' -> out += Sound(false, c.toString())
            }
            i++
        }
        return out
    }

    private fun render(sounds: List<Sound>): String {
        val out = StringBuilder()
        val halant = (0x94D + shift).toChar()
        sounds.forEachIndexed { i, s ->
            val prev = sounds.getOrNull(i - 1)
            val next = sounds.getOrNull(i + 1)
            if (s.vowel) {
                val (alone, sign) = VOWELS.getValue(s.id)
                if (prev == null || prev.vowel) out.append((alone + shift).toChar())
                else if (s.id == "a" && next == null) out.append((0x93E + shift).toChar())
                else if (sign == 0x94C && w.code == "ml") out.append('\u0D57') // today's spelling of this sign
                else if (sign != 0) out.append((sign + shift).toChar())
                return@forEachIndexed
            }
            val nasal = (s.id == "n" || s.id == "m") && next != null && !next.vowel && i > 0 && next.id !in setOf("y", "r", "l", "v", "w", "h", "n", "m")
            if (nasal && w.code != "ta") {
                out.append((0x902 + shift).toChar())
                return@forEachIndexed
            }
            if (nasal) {
                out.append(if (next.id in setOf("k", "g", "kh", "gh")) '\u0B99' else if (s.id == "m") '\u0BAE' else '\u0BA9').append(halant)
                return@forEachIndexed
            }
            if (next == null && w.code == "ml" && s.id in ML_FINAL) {
                out.append(ML_FINAL.getValue(s.id))
                return@forEachIndexed
            }
            out.append(
                when {
                    w.code == "ta" && s.id == "n" && i == 0 -> "\u0BA8"
                    s.id == "y" && w.code == "bn" && prev?.vowel == false -> "\u09AF"
                    else -> OWN[w.code]?.get(s.id) ?: (CONSONANTS.getValue(s.id) + shift).toChar().toString()
                }
            )
            if (next == null && w.code in setOf("ta", "te", "kn", "ml") || next != null && !next.vowel) out.append(halant)
        }
        return out.toString()
    }

    private companion object {
        val RUN = Regex("[A-Za-z]+(?:'[A-Za-z]+)*")

        /** Always spelled, even when the whole message is in capitals. */
        val INITIALS = "sos otp atm sms gps ndrf sdrf crpf bsf cpr ngo id tv pm am sp dm".split(" ").toSet()

        /** Short words people type in capitals for force; not initials. */
        val CAPITAL_WORDS = ("aids covid nasa isro pin sim pan nato help stop fire flood water food safe now go run come yes no not " +
            "ok the and of to in on at by for from with is are was be has have had will you your my me we our he she his her " +
            "they them this that all any some one two new send near road house child need urgent please here there where").split(" ").toSet()
        val VOWEL_PAIRS = listOf(
            "aa" to "aa", "ai" to "ai", "au" to "au", "ee" to "ii", "ea" to "ii", "ie" to "ii", "oo" to "uu",
            "ou" to "au", "oa" to "o", "ei" to "e", "ii" to "ii", "uu" to "uu",
        )
        val CONSONANT_PAIRS = listOf("chh", "ch", "sh", "kh", "gh", "jh", "th", "dh", "ph", "bh", "ck")
        val CONSONANTS = mapOf(
            "k" to 0x915, "kh" to 0x916, "g" to 0x917, "gh" to 0x918, "ch" to 0x91A, "chh" to 0x91B, "j" to 0x91C, "jh" to 0x91D,
            "t" to 0x91F, "th" to 0x925, "d" to 0x921, "dh" to 0x927, "n" to 0x928, "p" to 0x92A, "ph" to 0x92B, "b" to 0x92C,
            "bh" to 0x92D, "m" to 0x92E, "y" to 0x92F, "r" to 0x930, "l" to 0x932, "v" to 0x935, "w" to 0x935, "sh" to 0x936,
            "s" to 0x938, "h" to 0x939, "f" to 0x92B, "z" to 0x91C,
        )
        val VOWELS = mapOf(
            "a" to (0x905 to 0), "aa" to (0x906 to 0x93E), "i" to (0x907 to 0x93F), "ii" to (0x908 to 0x940), "u" to (0x909 to 0x941),
            "uu" to (0x90A to 0x942), "e" to (0x90F to 0x947), "ai" to (0x910 to 0x948), "o" to (0x913 to 0x94B), "au" to (0x914 to 0x94C),
        )

        /** Letters a script lacks or writes its own way. */
        val OWN: Map<String, Map<String, String>> = mapOf(
            "hi" to mapOf("f" to "\u092B\u093C", "z" to "\u091C\u093C"),
            "bn" to mapOf("v" to "\u09AD", "w" to "\u09AC", "y" to "\u09AF\u09BC"),
            "gu" to mapOf("z" to "\u0A9D"),
            "or" to mapOf("v" to "\u0B2D", "w" to "\u0B71", "y" to "\u0B5F"),
            "ml" to mapOf("z" to "\u0D38"),
            "ta" to mapOf(
                "k" to "\u0B95", "kh" to "\u0B95", "g" to "\u0B95", "gh" to "\u0B95", "ch" to "\u0B9A", "chh" to "\u0B9A",
                "j" to "\u0B9C", "jh" to "\u0B9C", "z" to "\u0B9C", "t" to "\u0B9F", "d" to "\u0B9F", "th" to "\u0BA4", "dh" to "\u0BA4",
                "n" to "\u0BA9", "p" to "\u0BAA", "ph" to "\u0BAA", "b" to "\u0BAA", "bh" to "\u0BAA", "f" to "\u0B83\u0BAA",
                "sh" to "\u0BB7", "s" to "\u0BB8", "h" to "\u0BB9",
            ),
        )
        val ML_FINAL = mapOf("n" to '\u0D7B', "r" to '\u0D7C', "l" to '\u0D7D', "m" to '\u0D02')
    }
}

/** English word -> native spelling, one "word<TAB>native[<TAB>L]" per line; L marks initials spelled as letters. */
class LatinLexicon private constructor(private val words: Map<String, String>, private val initials: Set<String>) {
    internal fun word(word: String): String? = words[word]
    internal fun isInitials(word: String) = word in initials

    companion object {
        val EMPTY = LatinLexicon(emptyMap(), emptySet())

        fun parse(lines: Sequence<String>): LatinLexicon {
            val words = HashMap<String, String>()
            val initials = HashSet<String>()
            for (line in lines) {
                val c = line.split('\t')
                if (c.size == 2) words[c[0]] = c[1] else if (c.size > 2) initials += c[0]
            }
            return LatinLexicon(words, initials)
        }
    }
}

/** A letter or a vowel sign or other mark that belongs to a letter. */
internal fun Char.isSpokenChar(): Boolean = isLetter() || when (Character.getType(this).toByte()) {
    Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
    else -> false
}
