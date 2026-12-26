package com.chmod777.itantra.rules

/** How the user wants to read times. */
enum class ClockStyle { PHONE, H24, H12 }

/**
 * A time of day as wheels of digits: two for the hour, two for the minutes, and one for AM and PM
 * when hours count to twelve. Whatever is turned, the result is a time that exists.
 */
data class WheelTime(val minuteOfDay: Int, val twelveHour: Boolean) {
    data class Wheel(val name: String, val options: List<String>, val chosen: Int)

    private val pm = minuteOfDay >= 12 * 60
    private val shownHour = (minuteOfDay / 60).let { if (twelveHour) (it + 11) % 12 + 1 else it }
    private val minute = minuteOfDay % 60

    /** Which second digits go with this first digit of the hour. */
    private fun ones(tens: Int): IntRange = when {
        twelveHour -> if (tens == 0) 1..9 else 0..2
        else -> if (tens == 2) 0..3 else 0..9
    }

    fun wheels(): List<Wheel> {
        val ones = ones(shownHour / 10)
        return listOf(
            Wheel("Hour, first digit", (0..if (twelveHour) 1 else 2).map { "$it" }, shownHour / 10),
            Wheel("Hour, second digit", ones.map { "$it" }, shownHour % 10 - ones.first),
            Wheel("Minutes, first digit", (0..5).map { "$it" }, minute / 10),
            Wheel("Minutes, second digit", (0..9).map { "$it" }, minute % 10),
        ) + if (twelveHour) listOf(Wheel("AM or PM", listOf("AM", "PM"), if (pm) 1 else 0)) else emptyList()
    }

    /** [wheel] now shows its option number [option]. */
    fun turned(wheel: Int, option: Int): WheelTime {
        val now = wheels()
        if (option !in now[wheel].options.indices) return this
        val tens = if (wheel == 0) option else shownHour / 10
        val digit = if (wheel == 1) now[1].options[option].toInt() else shownHour % 10
        val shown = tens * 10 + digit.coerceIn(ones(tens))
        val afternoon = if (wheel == 4) option == 1 else pm
        val hour = if (twelveHour) shown % 12 + (if (afternoon) 12 else 0) else shown
        val minutes = (if (wheel == 2) option else minute / 10) * 10 + (if (wheel == 3) option else minute % 10)
        return copy(minuteOfDay = hour * 60 + minutes)
    }

    override fun toString(): String =
        if (twelveHour) "%d:%02d %s".format(shownHour, minute, if (pm) "PM" else "AM") else "%02d:%02d".format(shownHour, minute)
}

/** What a pair of times means, in words, so that hours past midnight are no surprise. */
fun DayWindow.inWords(): String {
    if (fromMinute == toMinute) return "Both times are the same, so this never applies."
    val length = Math.floorMod(toMinute - fromMinute, 24 * 60)
    val parts = listOfNotNull(
        (length / 60).takeIf { it > 0 }?.let { if (it == 1) "1 hour" else "$it hours" },
        (length % 60).takeIf { it > 0 }?.let { if (it == 1) "1 minute" else "$it minutes" },
    )
    return parts.joinToString(" ") + if (toMinute < fromMinute && toMinute != 0) ", until the next day" else ""
}
