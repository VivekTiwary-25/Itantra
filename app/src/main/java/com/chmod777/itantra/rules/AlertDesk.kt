package com.chmod777.itantra.rules

enum class Tone { ALARM, PRIORITY, RING, CHIME, SPEECH }

enum class Buzz { SHORT, NORMAL }

/** [lastsMs] is null for something that plays to its own end, like speech or a chime. [light]: the first ring of an SOS alarm, which may come with light. */
data class Sound(val id: String, val kind: SoundKind, val tone: Tone, val sinceMs: Long, val lastsMs: Long? = null, val light: Boolean = false)

/**
 * Everything that may make this phone sound or shake, decided in one place. It knows nothing about
 * Android: the caller tells it what happened, calls [step] and plays what comes back. Cards on the
 * screen are always shown, whatever this decides. Not safe to call from several threads.
 */
class AlertDesk(private val config: PlanConfig = PlanConfig.DEFAULT) {
    class Step(val stop: Boolean, val start: Sound?, val buzz: Buzz?)

    val sosRules = SosAlertRules(config)
    val messageRules = MessageSoundRules(config)
    private val arbiter = SoundArbiter(config)
    private val waiting = LinkedHashMap<String, Sound>()
    private val priority = HashMap<String, PriorityRing>()
    private val speechOf = HashMap<String, String>()
    private val fresh = HashSet<String>()
    private var playing: Sound? = null
    private var playingSinceMs = 0L
    private var buzz: Buzz? = null
    private var previews = 0

    /** False when nothing is due, so the caller can stop calling [step] every second. */
    val hasWork: Boolean get() = waiting.isNotEmpty() || priority.isNotEmpty() || playing != null || sosRules.nextTickAt() != null

    // ------------------------------------------------------------------ SOS

    fun onSos(sosId: String, person: String, receiving: SosReceiving, helpingSomeone: Boolean, listOnScreen: Boolean, nowMs: Long, proven: Boolean = true) {
        ringForSos(sosRules.onSos(sosId, person, receiving, helpingSomeone, nowMs, proven), nowMs)
        if (listOnScreen) onSosListSeen()
    }

    private fun ringForSos(sound: SosSound, nowMs: Long) = when (sound) {
        SosSound.SILENT -> Unit
        SosSound.NOTIFICATION -> offer(Sound(SOS, SoundKind.CHIME, Tone.CHIME, nowMs))
        SosSound.ALARM -> offer(Sound(SOS, SoundKind.RESPONDER_ALARM, Tone.ALARM, nowMs, config.alarmRingMs, light = sosRules.firstRing))
        SosSound.SHORT_TONE -> offer(Sound(SOS, SoundKind.RESPONDER_ALARM, Tone.ALARM, nowMs, config.helpingToneMs))
    }

    fun onSosListSeen() {
        sosRules.onSeen()
        waiting.remove(SOS)
    }

    fun onNoSosLeft() {
        sosRules.onAllEnded()
        waiting.remove(SOS)
    }

    fun muteSos(nowMs: Long) {
        sosRules.muteAll(nowMs)
        waiting.remove(SOS)
    }

    /** Someone accepted, or wrote, in the user's own SOS. */
    fun onOwnSos(nowMs: Long) = offer(Sound(OWN, SoundKind.OWN_SOS, Tone.CHIME, nowMs))

    // ------------------------------------------------------------------ messages

    fun onMessage(
        person: String, messageId: String, settings: ContactAlertSettings, soundsSerious: Boolean,
        quietHours: DayWindow?, minuteOfDay: Int, nowMs: Long,
    ): MessageAlert {
        val alert = messageRules.onMessage(person, settings, soundsSerious, quietHours, minuteOfDay, nowMs)
        when (alert) {
            MessageAlert.SILENT -> Unit
            MessageAlert.SHORT_VIBRATION -> buzz = buzz ?: Buzz.SHORT
            MessageAlert.VIBRATE -> buzz = Buzz.NORMAL
            // One shared chime, so that a pile held back by a call is one sound afterwards and not ten.
            MessageAlert.CHIME -> offer(Sound(CHIME, SoundKind.CHIME, Tone.CHIME, nowMs))
            MessageAlert.RING -> offer(Sound(CHIME, SoundKind.CHIME, Tone.RING, nowMs, config.contactRingMs))
            MessageAlert.READ_ALOUD -> say(person, messageId, nowMs)
            MessageAlert.PRIORITY_RING -> if (priority[person]?.isOver(nowMs) != false) priority[person] = PriorityRing(config, nowMs)
        }
        return alert
    }

    /** Reads one message aloud when its turn comes. Also for a tap on a notification. */
    fun say(person: String, messageId: String, nowMs: Long) {
        speechOf[messageId] = person
        offer(Sound(messageId, SoundKind.SPEECH, Tone.SPEECH, nowMs))
    }

    /** The user has opened what this person wrote. [keepSpeaking] when the opening was a request to hear it. */
    fun onPersonSeen(person: String, keepSpeaking: Boolean = false) {
        priority.remove(person)
        waiting.remove(PRIORITY + person)
        waiting.remove(CHIME)
        if (!keepSpeaking) speechOf.filterValues { it == person }.keys.toList().forEach { waiting.remove(it); speechOf.remove(it) }
    }

    fun isRingingFor(person: String) = person in priority

    /** The "Test ring" button: the same ring as the real one, until [onPersonSeen]. */
    fun testRing(person: String, nowMs: Long) { priority[person] = PriorityRing(config, nowMs) }

    // ------------------------------------------------------------------ trying out a sound

    /**
     * Plays what the user has just tapped in the sound settings, at once and again on every tap. It
     * counts towards no limit, and any real sound takes its place. Returns the id of what is played.
     */
    fun preview(sound: ContactSound, nowMs: Long): String {
        stopPreview()
        val id = PREVIEW + previews++
        when (sound) {
            ContactSound.VIBRATE -> buzz = Buzz.NORMAL
            ContactSound.CHIME -> offer(Sound(id, SoundKind.PREVIEW, Tone.CHIME, nowMs))
            ContactSound.RING -> offer(Sound(id, SoundKind.PREVIEW, Tone.RING, nowMs, config.previewRingMs))
            ContactSound.READ_ALOUD -> offer(Sound(id, SoundKind.PREVIEW, Tone.SPEECH, nowMs))
        }
        return id
    }

    fun stopPreview() { waiting.keys.removeAll { it.startsWith(PREVIEW) } }

    // ------------------------------------------------------------------ the one loudspeaker

    private fun offer(sound: Sound) {
        val held = waiting[sound.id]
        // An SOS ping that becomes an alarm replaces it. Otherwise the earlier one keeps its place.
        if (held != null && held.kind <= sound.kind) return
        waiting[sound.id] = sound
        fresh += sound.id
    }

    /** The player got to the end of [id] by itself. */
    fun finished(id: String) {
        waiting.remove(id)
        speechOf.remove(id)
        if (playing?.id == id) playing = null
    }

    /** Call after every change, and once a second while [hasWork]. */
    fun step(phone: SoundArbiter.Phone, nowMs: Long): Step {
        ringForSos(sosRules.tick(nowMs), nowMs)
        priority.entries.toList().forEach { (person, ring) ->
            if (ring.isRinging(nowMs)) offer(Sound(PRIORITY + person, SoundKind.PRIORITY_RING, Tone.PRIORITY, nowMs)) else waiting.remove(PRIORITY + person)
            if (ring.isOver(nowMs)) priority.remove(person)
        }
        playing?.let { if (it.lastsMs != null && nowMs - playingSinceMs >= it.lastsMs) waiting.remove(it.id, it) }

        val winner = arbiter.winner(waiting.values.map { SoundArbiter.Request(it.id, it.kind, it.sinceMs) }, phone, nowMs)?.let { waiting.getValue(it.id) }
        // Whatever has to wait says so once, by shaking. A preview is for this moment only and never waits.
        if (winner?.kind != SoundKind.PREVIEW) stopPreview()
        if (fresh.any { it in waiting && it != winner?.id }) buzz = Buzz.NORMAL
        fresh.clear()

        val before = playing
        val shake = buzz.also { buzz = null }
        if (winner == before) return Step(stop = false, start = null, buzz = shake)
        playing = winner
        playingSinceMs = nowMs
        return Step(stop = before != null, start = winner, buzz = shake)
    }

    private companion object {
        const val SOS = "sos"
        const val OWN = "own-sos"
        const val CHIME = "chime"
        const val PRIORITY = "priority:"
        const val PREVIEW = "preview:"
    }
}
