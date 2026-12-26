package com.chmod777.itantra.speechtext

/** Finds numbers of every kind in a text and replaces them with words. Digits must already be ASCII. */
internal abstract class NumberReader(protected val n: NumberWords) {
    protected abstract val plus: String
    protected abstract val minus: String
    protected abstract val point: String
    protected abstract val cues: Set<String>

    protected abstract fun date(day: Int, month: Int, year: String): String
    /** [pm] is null on a 24 hour clock. [typed] is the clock word the writer put after the time, if any. */
    protected abstract fun time(hour: Int, minute: Int, pm: Boolean?, before: String, typed: String): String
    protected abstract fun money(amount: String, sign: String, scale: String): String
    protected abstract fun percent(amount: String): String
    /** The measure in words, or null when this language has no word for it. */
    protected abstract fun measure(amount: String, unit: String): String?
    protected abstract fun ordinal(number: Int): String?
    protected abstract fun fraction(top: Int, bottom: Int): String
    /** Lakh, crore or thousand typed in Latin letters. */
    protected abstract fun bigWord(typed: String): String
    /** The language's own words for them, as typed after an amount of money. */
    protected open val bigWords: List<String> = emptyList()
    protected open val clockWord: String = "(?!)"

    private val moneyRegex by lazy {
        val big = (bigWords.map { Regex.escape(it) } + "[Ll]akhs?\\b|[Cc]rores?\\b|[Tt]housand\\b|[Kk]\\b").joinToString("|")
        Regex("(\u20B9|\\b[Rr][Ss]\\.?|\\bINR|\\bUS\\$|\\$|\\bUSD|\u20AC|\u00A3)\\s*($AMOUNT)(?:/-|((?:\\s*(?:$big))?))")
    }

    fun read(text: String): String {
        var t = ISO_DATE.swap(text) { dated(it.groupValues[3], it.groupValues[2], it.groupValues[1]) }
        t = DATE.swap(t) { dated(it.groupValues[1], it.groupValues[3], it.groupValues[4]) }
        t = clock(t)
        t = MINUS.replace(t, "$minus ")
        t = PHONE.swap(t) { m -> if (isPhone(m.value)) phone(m.value) else null }
        t = moneyRegex.swap(t) { money(plain(it.groupValues[2]), it.groupValues[1], it.groupValues[3].trim()) }
        t = MONEY_AFTER.swap(t) { money(plain(it.groupValues[1]), it.groupValues[2].ifEmpty { "\u20B9" }, "") }
        t = BIG.swap(t) { "${number(it.groupValues[1])} ${bigWord(it.groupValues[2])}" }
        t = PERCENT.swap(t) { percent(number(it.groupValues[1])) }
        t = MEASURE.swap(t) { m ->
            val unit = m.groupValues[2]
            // "4G" is a network and "5M" is not metres.
            if (unit == "G" || unit == "M") null else UNIT_NAMES[unit.lowercase()]?.let { measure(m.groupValues[1], it) }
        }
        t = ORDINAL.swap(t) { m -> m.groupValues[1].toInt().takeIf { it in 1..31 }?.let(::ordinal) }
        t = cueRegex.swap(t) { m -> m.groupValues[1] + m.groupValues[2] + spacedDigits(m.groupValues[3]) }
        if (cueWord.containsMatchIn(t)) t = SHORT_NUMBER.swap(t) { m -> if (m.value in HELPLINES) n.digits(m.value) else null }
        t = FRACTION.swap(t) { m ->
            val (a, b) = m.destructured
            if (b.toInt() in 2..10 && a.toInt() < b.toInt()) fraction(a.toInt(), b.toInt()) else null
        }
        t = DOTTED.swap(t) { m -> m.value.split('.').joinToString(" $point ") { n.quantity(it) } }
        return NUMBER.swap(t) { if (YEAR.matches(it.value)) n.year(it.value) else number(it.value) }
    }

    /** "12,500.75" and "12500" as a quantity. */
    protected fun number(raw: String): String {
        val (whole, part) = (raw.replace(",", "") + ".").split('.')
        return n.quantity(whole) + if (part.isEmpty()) "" else " $point " + n.digits(part)
    }

    protected fun plain(raw: String) = raw.replace(",", "")

    private fun dated(day: String, month: String, year: String): String? {
        val d = day.toInt()
        val m = month.toInt()
        val y = if (year.length == 2) "20$year" else year
        return if (d in 1..31 && m in 1..12) date(d, m, y) else null
    }

    private fun clock(text: String): String {
        fun say(m: MatchResult, h: String, min: String, half: String, typed: String): String? {
            val hour = h.toInt()
            val pm = if (half.isEmpty()) null else half[0] in "pP"
            if (hour > 24 || pm != null && hour !in 1..12) return null
            return time(hour, min.ifEmpty { "0" }.toInt(), pm, text.substring(0, m.range.first).trimEnd(' ', ','), typed)
        }
        val typed = "(?:\\s*($clockWord))?"
        val t = Regex("(?<![\\d.:])(\\d{1,2}):([0-5]\\d)(?::[0-5]\\d)?(?![\\d:])(?:\\s*$HALF)?$typed").swap(text) {
            say(it, it.groupValues[1], it.groupValues[2], it.groupValues[3], it.groupValues[4])
        }
        val dotted = Regex("(?<![\\d.,])(\\d{1,2})(?:\\.([0-5]\\d))?\\s*$HALF$typed").swap(t) {
            say(it, it.groupValues[1], it.groupValues[2], it.groupValues[3], it.groupValues[4])
        }
        return Regex("(?<![\\d.,])(\\d{1,2})\\.([0-5]\\d)\\s*($clockWord)").swap(dotted) {
            say(it, it.groupValues[1], it.groupValues[2], "", it.groupValues[3])
        }
    }

    private fun isPhone(run: String): Boolean {
        val groups = run.split(NOT_DIGITS).filter { it.isNotEmpty() }
        val total = groups.sumOf { it.length }
        return total in 10..15 && (run[0] == '+' || groups.size == 1 || groups.size <= 5 && groups.any { it.length in 4..10 } && groups.none { it.length < 2 && it != "0" })
    }

    private fun phone(run: String): String {
        var groups = run.split(NOT_DIGITS).filter { it.isNotEmpty() }
        if (groups.size == 1) groups = split(groups[0], run[0] == '+')
        return (if (run[0] == '+') "$plus " else "") + groups.joinToString(", ") { n.digits(it) }
    }

    /** Pauses where people pause: country code, then five and five. */
    private fun split(d: String, international: Boolean): List<String> = when {
        d.length == 10 -> listOf(d.take(5), d.drop(5))
        d.length == 12 && (international || d.startsWith("91")) -> listOf(d.take(2), d.substring(2, 7), d.drop(7))
        d.length == 11 && d[0] == '0' -> listOf(d.take(1), d.substring(1, 6), d.drop(6))
        else -> d.chunked(4)
    }

    private fun spacedDigits(run: String) = Regex("\\d+").replace(run) { n.digits(it.value) }

    private val cueWord by lazy {
        Regex("(?<![\\p{L}\\p{M}])(?:" + (cues + LATIN_CUES).joinToString("|") { Regex.escape(it) } + ")", RegexOption.IGNORE_CASE)
    }

    /** After words such as "phone", "PIN" or "call", three to eight digits are a code, not a quantity. */
    private val cueRegex by lazy {
        val words = (cues + LATIN_CUES).sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        Regex("(?<![\\p{L}\\p{M}])($words)((?:[\\p{L}\\p{M}]{0,3}[\\s:.\\-\u2013#]+(?:$words)?){1,3})(\\d{3,8}(?:[ -]\\d{3,4})*)(?![\\d,.]*\\d)", RegexOption.IGNORE_CASE)
    }

    /** Replaces matches and keeps words apart: a space towards Latin letters or a word before, none before a native ending. */
    protected fun Regex.swap(text: String, words: (MatchResult) -> String?): String {
        val out = StringBuilder()
        var last = 0
        for (m in findAll(text)) {
            val say = words(m) ?: continue
            val before = text.getOrNull(m.range.first - 1)
            val after = text.getOrNull(m.range.last + 1)
            out.append(text, last, m.range.first)
            if (before != null && (before.isSpokenChar() || before.isDigit())) out.append(' ')
            out.append(say)
            if (after != null && (after in 'a'..'z' || after in 'A'..'Z' || after.isDigit())) out.append(' ')
            last = m.range.last + 1
        }
        return out.append(text, last, text.length).toString()
    }

    protected companion object {
        const val AMOUNT = "\\d+(?:,\\d{2,3})*(?:\\.\\d+)?"
        const val HALF = "([AaPp])(?:\\.\\s?[Mm]\\.?|\\s?[Mm])(?![A-Za-z])"
        val NOT_DIGITS = Regex("\\D+")
        val ISO_DATE = Regex("(?<!\\d)(\\d{4})-(\\d{1,2})-(\\d{1,2})(?!\\d)")
        val DATE = Regex("(?<![\\d./-])(\\d{1,2})([/.-])(\\d{1,2})\\2(\\d{4}|\\d{2})(?![\\d/-]|\\.\\d)")
        val PHONE = Regex("(?<![\\d.,])\\+?\\d(?:[ -]?\\(?\\d\\)?){9,14}(?![\\d]|[.,]\\d)")
        val MONEY_AFTER = Regex("($AMOUNT)\\s*(?:(\u20B9|[Rr][Ss]\\b\\.?|INR\\b|USD\\b|\\$|\u20AC|\u00A3)|/-)")
        val PERCENT = Regex("($AMOUNT)\\s*[%\uFF05]")
        val MEASURE = Regex("($AMOUNT)\\s*(km/hr?|kmph|kms?|kgs?|cms?|mm|mtrs?|m|gms?|g|mg|ml|ltrs?|l|ft|\u00B0\\s?[CF]|hrs?|mins?|secs?|kW|W|V|mAh|GB|MB)(?![A-Za-z\\d/])", RegexOption.IGNORE_CASE)
        val ORDINAL = Regex("(?<![\\d.,])(\\d{1,2})(?:st|nd|rd|th)(?![A-Za-z])")
        val FRACTION = Regex("(?<![\\d./])(\\d{1,2})/(\\d{1,2})(?![\\d/])")
        val DOTTED = Regex("(?<!\\d)\\d+(?:\\.\\d+){2,}")
        val NUMBER = Regex(AMOUNT)

        /** A minus sign, not a dash after a word, a number or a colon. */
        val MINUS = Regex("(?<![\\p{L}\\p{M}\\d):-])[-\u2212](?=\\d{1,6}(?!\\d))")
        val BIG = Regex("($AMOUNT)\\s*([Ll]akhs?|[Cc]rores?)(?![A-Za-z])")
        val SHORT_NUMBER = Regex("(?<![\\d.,])\\d{3,4}(?![\\d,.]*\\d)")

        /** Indian emergency and help numbers. In a message that speaks of calling, these are said digit by digit. */
        val YEAR = Regex("\\d{4}")
        val LATIN_CUES = listOf("phone", "mobile", "mob", "tel", "call", "dial", "helpline", "pin", "pincode", "otp", "code", "whatsapp", "number", "no")
        val UNIT_NAMES = mapOf(
            "km/h" to "kmph", "km/hr" to "kmph", "kmph" to "kmph", "km" to "km", "kms" to "km", "kg" to "kg", "kgs" to "kg", "cm" to "cm",
            "cms" to "cm", "mm" to "mm", "mtr" to "m", "mtrs" to "m", "m" to "m", "gm" to "g", "gms" to "g", "g" to "g", "mg" to "mg", "ml" to "ml",
            "ltr" to "l", "ltrs" to "l", "l" to "l", "ft" to "ft", "\u00B0c" to "celsius", "\u00B0 c" to "celsius", "\u00B0f" to "fahrenheit",
            "\u00B0 f" to "fahrenheit", "hr" to "hr", "hrs" to "hr", "min" to "min", "mins" to "min", "sec" to "sec", "secs" to "sec",
            "kw" to "kW", "w" to "W", "v" to "V", "mah" to "mAh", "gb" to "GB", "mb" to "MB",
        )
    }
}

/** Read and written one digit at a time, although they are short. */
internal val HELPLINES = setOf("100", "101", "102", "104", "108", "112", "139", "181", "1070", "1073", "1077", "1078", "1091", "1098", "1930")

internal class IndianNumberReader(private val w: SpokenWords) : NumberReader(IndianNumberWords(w)) {
    override val plus = w.plus
    override val minus = w.minus
    override val point = w.point
    override val cues = w.numberCues
    override val clockWord = Regex.escape(w.clockStem) + "[\\p{L}\\p{M}]*"

    override fun date(day: Int, month: Int, year: String): String {
        val d = n.quantity(day.toString())
        val m = w.months[month - 1]
        val y = n.year(year)
        return when (w.dateOrder) {
            DateOrder.DMY -> "$d $m $y"
            DateOrder.YMD -> "$y $m $d"
            DateOrder.TA -> "$m ${d.removeSuffix("\u0BC1")}\u0BBE\u0BAE\u0BCD \u0BA4\u0BC7\u0BA4\u0BBF $y"
        }
    }

    override fun time(hour: Int, minute: Int, pm: Boolean?, before: String, typed: String): String {
        val shown = if (hour == 24 || hour == 0) 12 else hour
        val h24 = when (pm) { null -> hour % 24; true -> hour % 12 + 12; false -> hour % 12 }
        val part = w.dayParts.first { it.covers(h24) }.word + " "
        // Midnight needs its day part: "twelve" alone would be noon. A part the writer typed is never doubled.
        val lead = if ((pm != null || hour % 24 == 0) && w.dayPartsTyped.none { before.endsWith(it) }) part else ""
        val count = if (shown == 1) w.one else n.quantity(shown.toString())
        if (minute == 0) {
            if (shown == 1 && w.hourOne != null) return lead + w.hourOne + typed.removePrefix(w.clockStem)
            return lead + count + if (typed.isEmpty() || typed == w.oClock.trim()) w.oClock else gap() + typed
        }
        // "5:30 గంటలకు": the writer's own ending carries the grammar, so keep it: "five thirty o'clock-at".
        if (typed.isNotEmpty() && w.oClock.startsWith(" ") && typed != w.oClock.trim()) return "$lead$count ${n.quantity(minute.toString())} $typed"
        val head = if (shown == 1 && w.hourOne != null) w.hourOne + " " else count + w.hourJoin
        val tail = if (minute == 1) w.one + w.minute else n.quantity(minute.toString()) + w.minutes
        return lead + head + tail
    }

    private fun gap() = if (w.oClock.startsWith(" ")) " " else ""

    override fun money(amount: String, sign: String, scale: String): String {
        val word = when (sign.uppercase()) {
            "$", "US$", "USD" -> w.dollars
            "\u20AC" -> w.euros
            "\u00A3" -> w.pounds
            else -> w.rupees
        }
        val (whole, part) = ("$amount.").split('.')
        val count = if (whole == "1") w.one else n.quantity(whole)
        val name = if (whole == "1" && word == w.rupees && scale.isEmpty()) w.rupee else word
        val main = if (word == w.rupees && w.rupeesFirst && whole != "1" && scale.isEmpty()) "$name $count" else "$count${if (scale.isEmpty()) "" else " " + (scaleWord(scale))} $name"
        return when {
            part.isEmpty() || part.all { it == '0' } -> main
            part.length == 2 && word == w.rupees && scale.isEmpty() -> "$main ${n.quantity(part.trimStart('0'))} ${if (part == "01") w.paise.first else w.paise.second}"
            else -> "$count ${w.point} ${n.digits(part)}${if (scale.isEmpty()) "" else " " + scaleWord(scale)} $name"
        }
    }

    override val bigWords = listOf(w.lakh, w.crore, w.thousand).filter { it.strip == null }.flatMap { listOf(it.word.first, it.word.second) }.distinct().sortedByDescending { it.length }

    override fun bigWord(typed: String) = scaleWord(typed)

    private fun scaleWord(scale: String) = if (scale in bigWords) scale else when (scale[0].lowercaseChar()) {
        'l' -> w.lakh.word.first
        'c' -> w.crore.word.first
        // Tamil and Malayalam only have the melted form; the full word for "one thousand" is the closest free word.
        else -> if (w.thousand.strip != null) w.thousand.one.first else w.thousand.word.first
    }

    override fun percent(amount: String) = if (w.percentFirst) "${w.percent} $amount" else "$amount ${w.percent}"

    override fun measure(amount: String, unit: String): String? {
        val count = if (amount == "1") w.one else number(amount)
        if (unit == "kmph") return w.perHour.replace("{n}", count)
        val (one, many) = w.measures[unit] ?: return null
        return "$count ${if (amount == "1") one else many}"
    }

    override fun ordinal(number: Int) = w.ordinals.getOrNull(number - 1)

    override fun fraction(top: Int, bottom: Int) =
        w.fractions["$top/$bottom"] ?: "${n.quantity(top.toString())} ${w.by} ${n.quantity(bottom.toString())}"
}

internal class EnglishNumberReader : NumberReader(EnglishNumberWords) {
    override val plus = "plus"
    override val minus = "minus"
    override val point = "point"
    override val cues = emptySet<String>()
    override val clockWord = "o'clock"
    private val months = "January February March April May June July August September October November December".split(" ")

    override fun date(day: Int, month: Int, year: String) = "${EnglishNumberWords.ordinal(day)} ${months[month - 1]} ${n.year(year)}"

    override fun time(hour: Int, minute: Int, pm: Boolean?, before: String, typed: String): String {
        val h = n.quantity((if (hour == 24 || hour == 0) 12 else hour).toString())
        val half = when { pm == true -> " pee em"; pm == false || hour % 24 == 0 -> " ay em"; else -> "" }
        return when {
            minute == 0 && half.isEmpty() -> "$h o'clock"
            minute == 0 -> h + half
            minute < 10 -> "$h oh ${n.quantity(minute.toString())}$half"
            else -> "$h ${n.quantity(minute.toString())}$half"
        }
    }

    override fun money(amount: String, sign: String, scale: String): String {
        val (many, one) = when (sign.uppercase()) {
            "$", "US$", "USD" -> "dollars" to "dollar"
            "\u20AC" -> "euros" to "euro"
            "\u00A3" -> "pounds" to "pound"
            else -> "rupees" to "rupee"
        }
        val (whole, part) = ("$amount.").split('.')
        val size = when (scale.firstOrNull()?.lowercaseChar()) { null -> ""; 'l' -> " lakh"; 'c' -> " crore"; else -> " thousand" }
        val main = "${n.quantity(whole)}$size ${if (whole == "1" && size.isEmpty()) one else many}"
        return when {
            part.isEmpty() || part.all { it == '0' } -> main
            part.length == 2 && size.isEmpty() -> "$main ${n.quantity(part.trimStart('0'))} ${if (many == "rupees") "paise" else "cents"}"
            else -> "${n.quantity(whole)} point ${n.digits(part)}$size $many"
        }
    }

    override fun percent(amount: String) = "$amount percent"

    override fun bigWord(typed: String) = if (typed[0] in "lL") "lakh" else "crore"

    override fun measure(amount: String, unit: String): String? {
        val name = NAMES[unit] ?: return null
        val one = amount == "1"
        val word = when {
            unit == "ft" -> if (one) "foot" else "feet"
            unit == "celsius" || unit == "fahrenheit" -> (if (one) "degree " else "degrees ") + name
            unit == "kmph" -> if (one) name else "kilometres per hour"
            one || unit == "mAh" -> name
            else -> name + "s"
        }
        return "${number(amount)} $word"
    }

    override fun ordinal(number: Int) = EnglishNumberWords.ordinal(number)

    override fun fraction(top: Int, bottom: Int) = when ("$top/$bottom") {
        "1/2" -> "half"
        "1/4" -> "one quarter"
        "3/4" -> "three quarters"
        else -> "${n.quantity(top.toString())} by ${n.quantity(bottom.toString())}"
    }

    private companion object {
        val NAMES = mapOf(
            "km" to "kilometre", "m" to "metre", "cm" to "centimetre", "mm" to "millimetre", "ft" to "foot", "kg" to "kilogram", "g" to "gram",
            "mg" to "milligram", "l" to "litre", "ml" to "millilitre", "celsius" to "Celsius", "fahrenheit" to "Fahrenheit", "min" to "minute",
            "sec" to "second", "hr" to "hour", "kW" to "kilowatt", "W" to "watt", "V" to "volt", "mAh" to "milliamp hour", "GB" to "gigabyte",
            "MB" to "megabyte", "kmph" to "kilometre per hour",
        )
    }
}
