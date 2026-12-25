package com.chmod777.itantra.rules

/** What the user picked for one contact. */
enum class ContactSound { VIBRATE, CHIME, READ_ALOUD, RING }

enum class MessageAlert { SILENT, SHORT_VIBRATION, VIBRATE, CHIME, READ_ALOUD, RING, PRIORITY_RING }

/** Hours of the day in minutes since midnight. A window may cross midnight. Equal ends mean "never". */
data class DayWindow(val fromMinute: Int, val toMinute: Int) {
    operator fun contains(minuteOfDay: Int): Boolean = when {
        fromMinute == toMinute -> false
        fromMinute < toMinute -> minuteOfDay in fromMinute until toMinute
        else -> minuteOfDay >= fromMinute || minuteOfDay < toMinute
    }
}

data class ContactAlertSettings(
    val sound: ContactSound = ContactSound.CHIME,
    /** Any message in these hours rings like an alarm. Null when switched off. */
    val priorityHours: DayWindow? = null,
    val ringIfSerious: Boolean = false,
)

/** How a new message sounds. One instance for the whole phone. Times are the monotonic clock. */
class MessageSoundRules(private val config: PlanConfig) {
    private val lastSoundFrom = HashMap<String, Long>()
    private val appSounds = ArrayDeque<Long>()
    private val arrivals = ArrayDeque<Long>()
    private var burst = false
    private var lastBurstVibration: Long? = null

    val inBurst: Boolean get() = burst

    fun onMessage(
        person: String,
        settings: ContactAlertSettings,
        soundsSerious: Boolean,
        quietHours: DayWindow?,
        minuteOfDay: Int,
        nowMs: Long,
    ): MessageAlert {
        refreshBurst(nowMs)
        arrivals.addLast(nowMs)
        // Priority people come before every limit and never use one up.
        if (settings.priorityHours?.contains(minuteOfDay) == true || (settings.ringIfSerious && soundsSerious)) return MessageAlert.PRIORITY_RING
        if (quietHours?.contains(minuteOfDay) == true) return MessageAlert.SILENT
        if (burst) return burstVibration(nowMs)

        lastSoundFrom[person]?.let { if (nowMs - it < config.personQuietMs) return MessageAlert.SILENT }
        if (appSounds.size >= config.appSounds) {
            burst = true
            return burstVibration(nowMs)
        }
        lastSoundFrom[person] = nowMs
        appSounds.addLast(nowMs)
        return when (settings.sound) {
            ContactSound.VIBRATE -> MessageAlert.VIBRATE
            ContactSound.CHIME -> MessageAlert.CHIME
            ContactSound.READ_ALOUD -> MessageAlert.READ_ALOUD
            ContactSound.RING -> MessageAlert.RING
        }
    }

    private fun burstVibration(nowMs: Long): MessageAlert {
        lastBurstVibration?.let { if (nowMs - it < config.burstVibrateEveryMs) return MessageAlert.SILENT }
        lastBurstVibration = nowMs
        return MessageAlert.SHORT_VIBRATION
    }

    private fun refreshBurst(nowMs: Long) {
        while (appSounds.isNotEmpty() && nowMs - appSounds.first() >= config.appSoundWindowMs) appSounds.removeFirst()
        while (arrivals.isNotEmpty() && nowMs - arrivals.first() >= config.burstEndsAfterMs) arrivals.removeFirst()
        if (burst && arrivals.size < config.burstEndsBelow) {
            burst = false
            lastBurstVibration = null
        }
    }
}

/** The ring of a priority person: a minute on, two minutes off, five times, until the user sees it. */
class PriorityRing(private val config: PlanConfig, private val startedAtMs: Long) {
    private var seen = false
    fun seen() { seen = true }

    fun isRinging(nowMs: Long): Boolean {
        val round = config.ringForMs + config.ringPauseMs
        val into = nowMs - startedAtMs
        return !seen && into >= 0 && into / round < config.ringTimes && into % round < config.ringForMs
    }

    fun isOver(nowMs: Long): Boolean =
        seen || nowMs - startedAtMs >= (config.ringForMs + config.ringPauseMs) * (config.ringTimes - 1) + config.ringForMs
}
