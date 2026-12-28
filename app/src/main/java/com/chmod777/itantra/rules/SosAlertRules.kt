package com.chmod777.itantra.rules

/** What to do with sound for an SOS. The card and the count are always updated. */
enum class SosSound { SILENT, NOTIFICATION, ALARM, SHORT_TONE }

/**
 * The one shared alert for other people's SOS on this phone. It belongs to the phone and not to a
 * connection, so nothing the other side does, such as restarting its app, resets a limit.
 * Times are this phone's monotonic clock.
 */
class SosAlertRules(private val config: PlanConfig) {
    /** When an SOS of theirs last made a sound. */
    private val lastFromPerson = HashMap<String, Long>()
    private val knownSos = LinkedHashSet<String>()
    private val sounds = ArrayDeque<Long>()
    private var mutedUntil = Long.MIN_VALUE

    private var cycleStart: Long? = null
    private var ringsInCycle = 0
    /** The alarm and the short tone together: at most one loud sound a minute, whichever it is. */
    private var lastLoudAt: Long? = null
    private var waitingForGap = false
    /** SOS from apps without a pass share one sound, whoever sends them. Only used with pass enforcement on. */
    private var lastUnprovenAt: Long? = null
    private var unprovenWaiting = false
    private var changed = false

    /** True once after something changed that [memory] keeps. */
    fun takeChanged(): Boolean = changed.also { changed = false }

    /**
     * What must not be forgotten when the phone is switched off: which SOS made their sound already, the
     * limits, "Mute all", and an alarm that nobody has seen. Times are written as the clock on the wall
     * shows them, because the other clock starts anew.
     */
    fun memory(nowMs: Long, wallMs: Long): String {
        fun wall(atMs: Long) = wallMs - (nowMs - atMs)
        return buildList {
            knownSos.forEach { add("known $it") }
            lastFromPerson.filterValues { nowMs - it < config.samePersonQuietMs }.forEach { (person, at) -> add("person $person ${wall(at)}") }
            sounds.forEach { add("sound ${wall(it)}") }
            if (isMuted(nowMs)) add("muted ${wall(mutedUntil)}")
            lastLoudAt?.let { add("loud ${wall(it)}") }
            lastUnprovenAt?.let { add("unproven ${wall(it)}") }
            cycleStart?.let { add("alarm ${wall(it)} $ringsInCycle") }
            if (waitingForGap) add("waiting")
            if (unprovenWaiting) add("unproven-waiting")
        }.joinToString("\n")
    }

    /** Takes over what [memory] wrote. A clock on the wall that was changed meanwhile can never make a limit longer than it is. */
    fun recall(memory: String, nowMs: Long, wallMs: Long) = memory.lineSequence().map { it.split(' ') }.forEach { words ->
        val at = words.lastOrNull()?.toLongOrNull()?.let { nowMs - (wallMs - it).coerceAtLeast(0) }
        when {
            words[0] == "known" && words.size == 2 -> knownSos += words[1]
            words[0] == "waiting" -> waitingForGap = lastLoudAt != null
            words[0] == "unproven-waiting" -> unprovenWaiting = true
            words[0] == "alarm" && words.size == 3 -> {
                cycleStart = nowMs - (wallMs - (words[1].toLongOrNull() ?: return@forEach)).coerceAtLeast(0)
                ringsInCycle = words[2].toIntOrNull()?.coerceAtLeast(1) ?: 1
            }
            at == null -> Unit
            words[0] == "person" && words.size == 3 -> lastFromPerson[words[1]] = at
            words[0] == "sound" -> sounds.addLast(at)
            words[0] == "loud" -> lastLoudAt = at
            words[0] == "unproven" -> lastUnprovenAt = at
            words[0] == "muted" -> mutedUntil = nowMs + (words[1].toLong() - wallMs).coerceIn(0, config.muteAllSosMs)
        }
    }

    fun muteAll(nowMs: Long) {
        mutedUntil = nowMs + config.muteAllSosMs
        changed = true
        stopCycle()
    }

    fun unmute() {
        mutedUntil = Long.MIN_VALUE
        changed = true
    }

    fun isMuted(nowMs: Long) = nowMs < mutedUntil

    /** [person] is whatever stable thing this phone knows the sender by. */
    fun onSos(sosId: String, person: String, receiving: SosReceiving, helpingSomeone: Boolean, nowMs: Long, proven: Boolean = true): SosSound {
        if (receiving == SosReceiving.OFF || !knownSos.add(sosId)) return SosSound.SILENT
        changed = true
        if (knownSos.size > config.sosSoundsRemembered) knownSos.remove(knownSos.first())
        if (!proven) return if (isMuted(nowMs)) SosSound.SILENT else unproven(receiving, helpingSomeone, nowMs)
        if (isMuted(nowMs)) return SosSound.SILENT
        val before = lastFromPerson[person]
        val sound = when (receiving) {
            SosReceiving.OFF -> SosSound.SILENT
            SosReceiving.NORMAL -> if (before != null && nowMs - before < config.samePersonQuietMs) SosSound.SILENT else normal(nowMs)
            SosReceiving.FIRST_RESPONDER -> if (helpingSomeone) tone(nowMs) else responder(nowMs)
        }
        if (sound != SosSound.SILENT) lastFromPerson[person] = nowMs
        return sound
    }

    private fun unproven(receiving: SosReceiving, helpingSomeone: Boolean, nowMs: Long): SosSound {
        if (receiving == SosReceiving.NORMAL) {
            if (lastUnprovenAt.let { it != null && nowMs - it < config.unprovenAlarmGapMs }) return SosSound.SILENT
            // Not counted with the others, so that a flood of these cannot use up the sounds of real ones.
            if (sounds.isNotEmpty() && nowMs - sounds.last() < config.sosSoundGapMs) return SosSound.SILENT
            lastUnprovenAt = nowMs
            return SosSound.NOTIFICATION
        }
        if (cycleStart != null) return SosSound.SILENT
        unprovenWaiting = true
        if (nowMs < unprovenDueAt()) return SosSound.SILENT // Rings from [tick], unless it is seen before.
        return unprovenRing(nowMs, if (helpingSomeone) SosSound.SHORT_TONE else SosSound.ALARM)
    }

    private fun unprovenDueAt() = maxOf(
        lastUnprovenAt?.plus(config.unprovenAlarmGapMs) ?: Long.MIN_VALUE,
        lastLoudAt?.plus(config.alarmNewPeopleGapMs) ?: Long.MIN_VALUE,
    )

    private fun unprovenRing(nowMs: Long, sound: SosSound): SosSound {
        unprovenWaiting = false
        lastUnprovenAt = nowMs
        lastLoudAt = nowMs
        return sound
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
        if (cycleStart != null || waitingForGap || unprovenWaiting) changed = true
        cycleStart = null
        ringsInCycle = 0
        waitingForGap = false
        unprovenWaiting = false
    }

    /** An alarm that nobody has answered is under way. */
    val alarmRunning: Boolean get() = cycleStart != null
    /** Not one of its repeats. */
    val firstRing: Boolean get() = ringsInCycle == 1

    /** The user has looked at the list. */
    fun onSeen() = stopCycle()

    /** Nobody is asking any more, so there is nothing left to ring for. */
    fun onAllEnded() = stopCycle()

    /** When [tick] next has something to do, or null. */
    fun nextTickAt(): Long? = listOfNotNull(provenTickAt(), if (unprovenWaiting) unprovenDueAt() else null).minOrNull()

    private fun provenTickAt(): Long? {
        if (waitingForGap) return lastLoudAt!! + config.alarmNewPeopleGapMs
        val start = cycleStart ?: return null
        return start + config.alarmSecondAfterMs + (ringsInCycle - 1) * config.alarmThenEveryMs
    }

    /** Call at [nextTickAt] or later. A late call rings once and never catches up with several. */
    fun tick(nowMs: Long): SosSound = ring(nowMs).also { if (it != SosSound.SILENT) changed = true }

    private fun ring(nowMs: Long): SosSound {
        val due = provenTickAt()
        if (due == null || nowMs < due) {
            return if (unprovenWaiting && nowMs >= unprovenDueAt()) unprovenRing(nowMs, SosSound.ALARM) else SosSound.SILENT
        }
        if (waitingForGap) return startCycle(nowMs)
        val start = cycleStart!!
        if (nowMs - start >= config.alarmForMs) {
            stopCycle()
            return SosSound.SILENT
        }
        while (provenTickAt()!! <= nowMs) ringsInCycle++
        lastLoudAt = nowMs
        return SosSound.ALARM
    }
}

/** Shows the first [max] unproven ones and says how many more there are. The order stays, and proven ones always show. */
fun <T> foldUnproven(list: List<T>, max: Int, isProven: (T) -> Boolean): Pair<List<T>, Int> {
    var unproven = 0
    val shown = list.filter { isProven(it) || ++unproven <= max }
    return shown to list.size - shown.size
}
