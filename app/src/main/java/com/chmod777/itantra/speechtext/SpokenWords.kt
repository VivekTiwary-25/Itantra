package com.chmod777.itantra.speechtext

/** How a language orders a date when it is read aloud. */
internal enum class DateOrder { DMY, YMD, TA }

/** The word for a part of the day, from hour [from] up to (not including) hour [to], on a 24 hour clock. */
internal class DayPart(private val from: Int, private val to: Int, val word: String) {
    fun covers(hour: Int) = if (from < to) hour in from until to else hour >= from || hour < to
}

/**
 * Words for thousand, lakh or crore. Every pair is (the form that ends a number, the form before more digits).
 * Tamil and Malayalam melt the count into the word: then [strip] is cut from the count and [word] is a suffix.
 */
internal class ScaleWords(
    val one: Pair<String, String>,
    val word: Pair<String, String>,
    val strip: String? = null,
    val five: Pair<String, String>? = null,
)

/** Everything one Indian language needs to read numbers, times, money and Latin letters aloud. */
internal class SpokenWords(
    val code: String,
    val digitZero: Char,
    val units: List<String>,
    val hundreds: List<Pair<String, String>>,
    val thousand: ScaleWords,
    val lakh: ScaleWords,
    val crore: ScaleWords,
    val yearHundred: String?,
    val one: String,
    val point: String,
    val percent: String,
    val percentFirst: Boolean,
    val rupees: String,
    val rupee: String,
    val rupeesFirst: Boolean,
    val paise: Pair<String, String>,
    val dollars: String,
    val euros: String,
    val pounds: String,
    val plus: String,
    val minus: String,
    val by: String,
    val at: String,
    val and: String,
    val dot: String,
    val degree: String,
    val months: List<String>,
    val dateOrder: DateOrder,
    val oClock: String,
    val hourJoin: String,
    val minutes: String,
    val minute: String,
    val hourOne: String?,
    val clockStem: String,
    val dayParts: List<DayPart>,
    val dayPartsTyped: Set<String>,
    val letters: List<String>,
    val measures: Map<String, Pair<String, String>>,
    val perHour: String,
    val ordinals: List<String>,
    val fractions: Map<String, String>,
    val numberCues: Set<String>,
) {
    /** First code point of the script's Unicode block; the Indian blocks are laid out in parallel. */
    val block: Int = digitZero.code - 0x66
}
