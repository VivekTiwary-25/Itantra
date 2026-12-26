package com.chmod777.itantra.rules

/** What to do with sound for an SOS. The card and the count are always updated. */
enum class SosSound { SILENT, NOTIFICATION, ALARM, SHORT_TONE }

/**
 * The one shared alert for other people's SOS on this phone. It belongs to the phone and not to a
 * connection, so nothing the other side does, such as restarting its app, resets a limit.
 * Times are this phone's monotonic clock.
 */
class SosAlertRules(private val config: PlanConfig) {
    private val lastFromPerson = HashMap<String, Long>()
    private val knownSos = HashSet<String>()
    private val sounds = ArrayDeque<Long>()
    private var mutedUntil = Long.MIN_VALUE

    private var cycleStart: Long? = null
    private var ringsInCycle = 0
    /** The alarm and the short tone together: at most one loud sound a minute, whichever it is. */
    private var lastLoudAt: Long? = null
    private var waitingForGap = false

    fun muteAll(nowMs: Long) {
        mutedUntil = nowMs + config.muteAllSosMs
        stopCycle()
    }

    fun unmute() { mutedUntil = Long.MIN_VALUE }
    fun isMuted(nowMs: Long) = nowMs < mutedUntil

    /** [person] is whatever stable thing this phone knows the sender by. */
    fun onSos(sosId: String, person: String, receiving: SosReceiving, helpingSomeone: Boolean, nowMs: Long): SosSound {
        if (receiving == SosReceiving.OFF || !knownSos.add(sosId)) return SosSound.SILENT
        val before = lastFromPerson.put(person, nowMs)
        if (isMuted(nowMs)) return SosSound.SILENT
        return when (receiving) {
            SosReceiving.OFF -> SosSound.SILENT
            SosReceiving.NORMAL -> {
                if (before != null && nowMs - before < config.samePersonQuietMs) SosSound.SILENT else normal(nowMs)
            }
            SosReceiving.FIRST_RESPONDER -> if (helpingSomeone) tone(nowMs) else responder(nowMs)
        }
    }

    private fun normal(nowMs: Long): SosSound {
        while (sounds.isNotEmpty() && nowMs - sounds.first() >= config.sosSoundWindowMs) sounds.removeFirst()
        if (sounds.size >= config.sosSoundsPerWindow) return SosSound.SILENT
        if (sounds.isNotEmpty() && nowMs - sounds.last() < config.sosSoundGapMs) return SosSound.SILENT
        sounds.addLast(nowMs)
        return SosSound.NOTIFICATION
    }

    private fun tone(nowMs: Long): SosSound {
        lastLoudAt?.let { if (nowMs - it < config.alarmNewPeopleGapMs) return SosSound.SILENT }
        lastLoudAt = nowMs
        return SosSound.SHORT_TONE
    }

    private fun responder(nowMs: Long): SosSound {
        if (cycleStart != null) return SosSound.SILENT // The alarm already running is shared.
        val last = lastLoudAt
        if (last != null && nowMs - last < config.alarmNewPeopleGapMs) {
            waitingForGap = true // Rings from [tick] as soon as the minute is over.
            return SosSound.SILENT
        }
        return startCycle(nowMs)
    }

    private fun startCycle(nowMs: Long): SosSound {
        cycleStart = nowMs
        ringsInCycle = 1
        lastLoudAt = nowMs
        waitingForGap = false
        return SosSound.ALARM
    }

    private fun stopCycle() {
        cycleStart = null
        ringsInCycle = 0
        waitingForGap = false
    }

    /** The user has looked at the list. */
    fun onSeen() = stopCycle()

    /** Nobody is asking any more, so there is nothing left to ring for. */
    fun onAllEnded() = stopCycle()

    /** When [tick] next has something to do, or null. */
    fun nextTickAt(): Long? {
        if (waitingForGap) return lastLoudAt!! + config.alarmNewPeopleGapMs
        val start = cycleStart ?: return null
        return start + config.alarmSecondAfterMs + (ringsInCycle - 1) * config.alarmThenEveryMs
    }

    /** Call at [nextTickAt] or later. A late call rings once and never catches up with several. */
    fun tick(nowMs: Long): SosSound {
        val due = nextTickAt() ?: return SosSound.SILENT
        if (nowMs < due) return SosSound.SILENT
        if (waitingForGap) return startCycle(nowMs)
        val start = cycleStart!!
        if (nowMs - start >= config.alarmForMs) {
            stopCycle()
            return SosSound.SILENT
        }
        while (nextTickAt()!! <= nowMs) ringsInCycle++
        lastLoudAt = nowMs
        return SosSound.ALARM
    }
}
