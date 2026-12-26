package com.chmod777.itantra.speechtext

/**
 * Writes dictated phone numbers, amounts of rupees and clock times as digits. The opposite of [NumberReader].
 *
 * It never guesses. Something is only written as digits when the words next to each other can mean
 * exactly one number: "two three hundred rupees" may be two or three hundred, so it stays in words.
 */
class DigitWriter(language: String) {
    private class Token(val text: String, val from: Int, val to: Int) { val word = fold(text) }
    private class Part(val words: List<String>, val value: Long, val level: Int)

    private val w = SpokenWordTables.all[language]
    private val parts: Map<String, List<Part>> by lazy { (if (w != null) indian(w) else english()).groupBy { it.words[0] } }
    private val digits: Map<String, Int> by lazy {
        val names = (0..9).associateBy { fold(w?.units?.get(it) ?: EnglishNumberWords.digits("$it")) }
        names + (if (w == null) mapOf("oh" to 0) else emptyMap()) + SPELLINGS[language].orEmpty().filterValues { it < 10 }.map { fold(it.key) to it.value }
    }
    /** Words that change the number after them. A number touching one of them is left alone. */
    private val changers = (CHANGERS[language].orEmpty() + listOfNotNull(w?.point, w?.minus)).flatMap { it.split(' ') }.map(::fold).toSet()
    private val quarters = QUARTERS[language].orEmpty().mapKeys { fold(it.key) }
    private val numberWords by lazy { parts.values.flatten().flatMap { it.words }.toSet() + digits.keys + changers + quarters.keys }
    private val rupees = (if (w != null) listOf(w.rupees, w.rupee) else listOf("rupees", "rupee")).plus(RUPEES[language].orEmpty()).map(::fold).toSet()
    private val dayParts = w?.let { it.dayPartsTyped + it.dayParts.map(DayPart::word) }.orEmpty().map { fold(it.substringAfterLast(' ')) }.toSet()

    fun write(text: String): String {
        val tokens = WORD.findAll(text).map { Token(it.value, it.range.first, it.range.last + 1) }.toList()
        val changes = ArrayList<Triple<Int, Int, String>>()
        var at = 0
        while (at < tokens.size) {
            val end = if (isNumber(tokens[at])) runEnd(text, tokens, at) else at
            if (end == at) { at++; continue }
            val done = phone(tokens, at, end) ?: money(text, tokens, at, end) ?: time(text, tokens, at, end)
            if (done != null) changes += done
            at = maxOf(end, tokens.indexOfFirst { it.from >= (done?.second ?: 0) }.let { if (it < 0) tokens.size else it })
        }
        return changes.foldRight(text) { (from, to, new), s -> s.replaceRange(from, to, new) }
    }

    private fun isNumber(t: Token) = t.word in numberWords || t.text.any(Char::isDigit)

    /** All number words that touch each other, also over a comma: they have to make sense together. */
    private fun runEnd(text: String, tokens: List<Token>, start: Int): Int {
        var end = start + 1
        while (end < tokens.size && text.substring(tokens[end - 1].to, tokens[end].from).all { it == ' ' || it == '-' || it == ',' }) {
            val joins = w == null && tokens[end].word == "and" && tokens.getOrNull(end + 1)?.let(::isNumber) == true
            if (isNumber(tokens[end]) || joins) end++ else break
        }
        return end
    }

    private fun phone(tokens: List<Token>, from: Int, to: Int): Triple<Int, Int, String>? {
        val number = StringBuilder()
        var times = 1
        for (t in tokens.subList(from, to)) {
            val repeat = if (w == null) REPEATS[t.word] else null
            if (repeat != null && times == 1) { times = repeat; continue }
            val digit = digits[t.word] ?: return null
            repeat(times) { number.append(digit) }
            times = 1
        }
        if (times != 1 || number.length < SHORTEST && number.toString() !in HELPLINES) return null
        return Triple(tokens[from].from, tokens[to - 1].to, number.toString())
    }

    private fun money(text: String, tokens: List<Token>, from: Int, to: Int): Triple<Int, Int, String>? {
        val name = tokens.getOrNull(to)?.takeIf { it.word in rupees && text.substring(tokens[to - 1].to, it.from).isBlank() } ?: return null
        val amount = quantity(text, tokens, from, to)?.takeIf { it > 0 } ?: return null
        return Triple(tokens[from].from, name.to, "\u20B9" + grouped(amount))
    }

    private fun time(text: String, tokens: List<Token>, from: Int, to: Int): Triple<Int, Int, String>? =
        if (w == null) englishTime(text, tokens, from, to) else indianTime(w, text, tokens, from, to)

    private fun indianTime(w: SpokenWords, text: String, tokens: List<Token>, from: Int, to: Int): Triple<Int, Int, String>? {
        // Bengali and Odia write the clock word onto the hour, and the same ending also counts things. Those stay in words.
        if (!w.oClock.startsWith(" ")) return null
        val stem = fold(w.clockStem)
        val start = tokens[from].from
        val dayPart = from > 0 && tokens[from - 1].word in dayParts
        val clock = tokens.getOrNull(to)?.takeIf { it.word.startsWith(stem) || it.word == fold(w.hourJoin.trim()) } ?: return null
        quarters[tokens[from].word]?.let { minute ->
            val alone = minute >= 60
            if (alone) return if (to - from == 1 && clock.word.startsWith(stem)) Triple(start, tokens[to - 1].to, "${minute / 60}:${two(minute % 60)}") else null
            val hour = quantity(text, tokens, from + 1, to)?.takeIf { it in 1..12 }?.toInt() ?: return null
            val shown = if (minute == 45) (if (hour == 1) 12 else hour - 1) else hour
            return Triple(start, tokens[to - 1].to, "$shown:${two(minute)}").takeIf { clock.word.startsWith(stem) }
        }
        val hour = quantity(text, tokens, from, to)?.takeIf { it in 1..12 } ?: return null
        // "Five hours thirty minutes" sounds the same as half past five here, unless a part of the day comes first.
        val sure = dayPart || w.code !in HOURS_LIKE_CLOCK
        if (clock.word == fold(w.hourJoin.trim())) minutes(w, text, tokens, to + 1)?.let { (minute, end) ->
            return if (sure) Triple(start, end, "$hour:${two(minute)}") else null
        }
        return if (clock.word.startsWith(stem) && sure) Triple(start, tokens[to - 1].to, "$hour") else null
    }

    private fun minutes(w: SpokenWords, text: String, tokens: List<Token>, from: Int): Pair<Int, Int>? {
        if (from >= tokens.size || !isNumber(tokens[from])) return null
        val to = runEnd(text, tokens, from)
        val name = tokens.getOrNull(to)?.takeIf { it.word == fold(w.minutes.trim()) || it.word == fold(w.minute.trim()) } ?: return null
        return quantity(text, tokens, from, to)?.takeIf { it in 1..59 }?.let { it.toInt() to name.to }
    }

    private fun englishTime(text: String, tokens: List<Token>, from: Int, to: Int): Triple<Int, Int, String>? {
        val start = tokens[from].from
        val end = tokens[to - 1].to
        val next = tokens.getOrNull(to)?.takeIf { text.substring(end, it.from).isBlank() }
        val half = next?.word in setOf("am", "pm", "a.m", "p.m")
        val whole = quantity(text, tokens, from, to)?.takeIf { it in 1..12 }
        if (whole != null) {
            val before = tokens.getOrNull(from - 1)?.word
            val first = tokens.getOrNull(from - 2)?.word
            val minute = when { first == "half" && before == "past" -> 30; first == "quarter" && before == "past" -> 15; first == "quarter" && before == "to" -> 45; else -> null }
            if (minute != null) return Triple(tokens[from - 2].from, end, "${if (minute != 45) whole else if (whole == 1L) 12 else whole - 1}:${two(minute)}")
            // "Number five am I": a small "am" after a bare hour is not enough.
            val said = next?.word == "o'clock" || half && next?.text != "am"
            return if (said) Triple(start, end, "$whole") else null
        }
        if (!half || to - from < 2) return null
        val hour = quantity(text, tokens, from, from + 1)?.takeIf { it in 1..12 } ?: return null
        val rest = if (tokens[from + 1].word == "oh") from + 2 else from + 1
        val minute = quantity(text, tokens, rest, to) ?: return null
        return if (minute in (if (rest == from + 2) 1..9 else 10..59)) Triple(start, end, "$hour:${two(minute.toInt())}") else null
    }

    /** The one number that these words mean, or null when they mean none or more than one. */
    private fun quantity(text: String, tokens: List<Token>, from: Int, to: Int): Long? {
        if (from >= to || (from + 1 until to).any { ',' in text.substring(tokens[it - 1].to, tokens[it].from) }) return null
        val words = tokens.subList(from, to).map { it.word }
        val found = HashSet<Long>()
        fun go(at: Int, level: Int, sum: Long) {
            if (at == words.size) { found += sum; return }
            val next = if (w == null && words[at] == "and" && at > 0 && level > 0) at + 1 else at
            for (p in parts[words.getOrNull(next)].orEmpty()) {
                if (p.level < level && next + p.words.size <= words.size && words.subList(next, next + p.words.size) == p.words) go(next + p.words.size, p.level, sum + p.value)
            }
        }
        go(0, CRORE + 1, 0)
        return found.singleOrNull()
    }

    private fun indian(w: SpokenWords): List<Part> {
        val n = IndianNumberWords(w)
        val out = ArrayList<Part>()
        fun add(words: String, value: Long, level: Int) { out += Part(words.split(' ').map(::fold), value, level) }
        for (i in 0..99) add(w.units[i], i.toLong(), 0)
        add(w.one, 1, 0)
        for ((word, value) in SPELLINGS[w.code].orEmpty()) add(word, value.toLong(), 0)
        w.hundreds.forEachIndexed { i, (last, more) ->
            for (form in setOf(last, more)) {
                add(form, (i + 1) * 100L, 1)
                if (' ' in form) add(form.replace(" ", ""), (i + 1) * 100L, 1)
                // Bengali is written both ways.
                if (form.endsWith("\u09B6\u09CB")) add(form.dropLast(1), (i + 1) * 100L, 1)
            }
        }
        for ((size, level) in listOf(1_000L to 2, 100_000L to 3, 10_000_000L to CRORE)) for (count in 1..99) {
            add(n.quantity("${count * size}"), count * size, level)
            // The form before more digits is whatever is left when a last "one" is taken off.
            add(n.quantity("${count * size + 1}").removeSuffix(" " + w.units[1]), count * size, level)
        }
        return out.distinctBy { it.words to it.value }
    }

    private fun english(): List<Part> = buildList {
        val n = EnglishNumberWords
        for (i in 0..99) add(Part(n.quantity("$i").split(' '), i.toLong(), 0))
        for ((size, level) in listOf(100L to 1, 1_000L to 2, 100_000L to 3, 10_000_000L to CRORE)) {
            for (count in 1..(if (size == 100L) 9 else 99)) add(Part(n.quantity("${count * size}").split(' '), count * size, level))
        }
        for ((name, size, level) in listOf(Triple("lakhs", 100_000L, 3), Triple("crores", 10_000_000L, CRORE))) {
            for (count in 1..99) add(Part(n.quantity("$count").split(' ') + name, count * size, level))
        }
    }

    private fun grouped(n: Long): String {
        val s = n.toString()
        if (s.length <= 3) return s
        return s.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
    }

    private fun two(n: Int) = n.toString().padStart(2, '0')

    private companion object {
        const val CRORE = 4
        /** A PIN code has six digits. Fewer digits in a row may just be counting. */
        const val SHORTEST = 6
        val WORD = Regex("[\\p{L}\\p{M}\\p{N}\u200C\u200D]+(?:['\u2019.][\\p{L}\\p{M}\\p{N}]+)*")
        val REPEATS = mapOf("double" to 2, "triple" to 3)
        val HOURS_LIKE_CLOCK = setOf("kn", "ml", "ta", "te")

        /** Spellings that differ but sound the same: joiners, the dot below, and the two nasal signs. */
        fun fold(word: String) = java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFD).lowercase()
            .replace('\u2019', '\'').filter { it !in "\u200C\u200D\u093C\u09BC\u0B3C" }.replace('\u0901', '\u0902')

        val SPELLINGS = mapOf(
            "hi" to mapOf("छः" to 6, "छे" to 6, "छै" to 6, "पन्द्रह" to 15, "पंद्रा" to 15, "अट्ठारह" to 18, "उन्तीस" to 29),
            "mr" to mapOf("सहा" to 6),
        )
        val RUPEES = mapOf("hi" to listOf("रुपए", "रूपये", "रूपए", "रुपय"), "mr" to listOf("रुपए", "रूपये"), "te" to listOf("రూపాయల"))
        val CHANGERS = mapOf(
            "en" to listOf("half", "quarter", "point", "minus", "hundred", "thousand", "lakh", "crore", "million", "billion", "double", "triple", "dozen"),
            "hi" to listOf("साढ़े", "सवा", "पौने", "पौन", "डेढ़", "ढाई", "अढ़ाई", "आधा", "सौ", "हज़ार", "लाख", "करोड़", "माइनस", "पॉइंट", "डबल", "ट्रिपल"),
            "bn" to listOf("সাড়ে", "সওয়া", "পৌনে", "দেড়", "আড়াই", "শ", "শো", "হাজার", "লাখ", "কোটি"),
            "gu" to listOf("સાડા", "સવા", "પોણા", "પોણો", "દોઢ", "અઢી", "સો", "હજાર", "લાખ", "કરોડ"),
            "mr" to listOf("साडे", "सव्वा", "पावणे", "दीड", "अडीच", "शे", "हजार", "लाख", "कोटी"),
            "or" to listOf("ସାଢ଼େ", "ସାଢେ", "ସୱା", "ପଉଣେ", "ଦେଢ଼", "ଅଢ଼େଇ", "ଶହ", "ହଜାର", "ଲକ୍ଷ", "କୋଟି"),
        )
        /** Minutes added by the word before the hour. 60 and more: a whole time in one word, in minutes. */
        val QUARTERS = mapOf(
            "hi" to mapOf("साढ़े" to 30, "सवा" to 15, "पौने" to 45, "डेढ़" to 90, "ढाई" to 150),
            "gu" to mapOf("સાડા" to 30, "સવા" to 15, "પોણા" to 45, "દોઢ" to 90, "અઢી" to 150),
        )
    }
}
