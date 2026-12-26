package com.chmod777.itantra.speechtext

/** Whole numbers as words, with Indian grouping (thousand, lakh, crore). Input is ASCII digits. */
internal interface NumberWords {
    /** One digit at a time: phone numbers, codes, digits after a decimal point. */
    fun digits(digits: String): String

    /** As a quantity. Anything with a leading zero, or longer than 15 digits, is read digit by digit instead. */
    fun quantity(digits: String): String

    /** A year such as 1998, where the language has its own way of saying it. */
    fun year(digits: String): String = quantity(digits)
}

internal fun readsAsDigits(digits: String) = digits.length > 15 || (digits.length > 1 && digits[0] == '0')

internal class IndianNumberWords(private val w: SpokenWords) : NumberWords {
    override fun digits(digits: String) = digits.map { w.units[it - '0'] }.joinToString(" ")

    override fun quantity(digits: String) = if (readsAsDigits(digits)) digits(digits) else cardinal(digits.toLong())

    override fun year(digits: String): String {
        val n = digits.toInt()
        if (w.yearHundred == null || digits.length != 4 || n !in 1100..1999) return quantity(digits)
        val head = w.units[n / 100] + w.yearHundred
        return if (n % 100 == 0) head else head + " " + w.units[n % 100]
    }

    private fun cardinal(n: Long): String {
        if (n < 100) return w.units[n.toInt()]
        val out = ArrayList<String>()
        val crore = n / 10_000_000
        var rest = (n % 10_000_000).toInt()
        fun form(p: Pair<String, String>) = if (rest == 0) p.first else p.second
        if (crore > 0) out += if (crore < 100) scaled(crore.toInt(), w.crore, ::form) else cardinal(crore) + " " + form(w.crore.word)
        for ((size, scale) in listOf(100_000 to w.lakh, 1_000 to w.thousand)) {
            val count = rest / size
            rest %= size
            if (count > 0) out += scaled(count, scale, ::form)
        }
        val hundred = rest / 100
        rest %= 100
        if (hundred > 0) out += form(w.hundreds[hundred - 1])
        if (rest > 0) out += w.units[rest]
        return out.joinToString(" ")
    }

    private fun scaled(count: Int, scale: ScaleWords, form: (Pair<String, String>) -> String): String = when {
        count == 1 -> form(scale.one)
        count == 5 && scale.five != null -> form(scale.five)
        scale.strip != null -> w.units[count].removeSuffix(scale.strip) + form(scale.word)
        else -> w.units[count] + " " + form(scale.word)
    }
}

internal object EnglishNumberWords : NumberWords {
    private val ones = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(" ")
    private val tens = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
    private val irregular = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "five" to "fifth",
        "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth",
    )

    override fun digits(digits: String) = digits.map { ones[it - '0'] }.joinToString(" ")

    override fun quantity(digits: String) = if (readsAsDigits(digits)) digits(digits) else cardinal(digits.toLong())

    override fun year(digits: String): String {
        val n = digits.toInt()
        if (digits.length != 4 || !(n in 1100..1999 || n in 2010..2099)) return quantity(digits)
        val head = cardinal(n / 100L)
        return when (val low = n % 100) {
            0 -> "$head hundred"
            in 1..9 -> "$head oh ${ones[low]}"
            else -> "$head ${cardinal(low.toLong())}"
        }
    }

    fun ordinal(n: Int): String {
        val words = cardinal(n.toLong()).split(" ")
        val last = words.last()
        val end = irregular[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return (words.dropLast(1) + end).joinToString(" ")
    }

    private fun cardinal(n: Long): String {
        if (n < 20) return ones[n.toInt()]
        if (n < 100) return tens[(n / 10).toInt()] + if (n % 10 > 0) " " + ones[(n % 10).toInt()] else ""
        for ((size, name) in listOf(10_000_000L to "crore", 100_000L to "lakh", 1_000L to "thousand", 100L to "hundred")) {
            if (n >= size) return cardinal(n / size) + " " + name + if (n % size > 0) " " + cardinal(n % size) else ""
        }
        error("unreachable")
    }
}
