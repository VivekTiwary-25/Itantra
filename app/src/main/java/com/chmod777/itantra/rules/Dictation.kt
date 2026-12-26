package com.chmod777.itantra.rules

/**
 * Cuts what the microphone hears into pieces of speech. It is told for every short frame whether
 * there is a voice in it, and hands over a piece at each pause. Listening goes on meanwhile.
 */
class SpeechCutter(private val config: PlanConfig = PlanConfig.DEFAULT, private val sampleRate: Int = 16_000) {
    /** [last] is false when a very long stretch had to be cut in the middle. */
    class Piece(val samples: ShortArray, val last: Boolean)

    private val before = ArrayDeque<ShortArray>()
    private var beforeSamples = 0
    private val piece = ArrayList<ShortArray>()
    private var pieceSamples = 0
    private var voiceSamples = 0
    private var silentSamples = 0

    /** The person is speaking, or paused only just now. */
    var speaking = false
        private set

    private fun samples(ms: Long) = (ms * sampleRate / 1_000).toInt()

    fun onFrame(frame: ShortArray, voice: Boolean): Piece? {
        if (!speaking) {
            // Kept so that the first sound of the first word is not lost.
            before.addLast(frame)
            beforeSamples += frame.size
            voiceSamples = if (voice) voiceSamples + frame.size else 0
            while (beforeSamples - before.first().size >= samples(config.speechLeadMs) + voiceSamples) beforeSamples -= before.removeFirst().size
            // A click or a knock is not speech.
            if (voiceSamples < samples(config.speechStartMs)) return null
            speaking = true
            silentSamples = 0
            piece += before
            pieceSamples = beforeSamples
            before.clear()
            beforeSamples = 0
            return null
        }
        piece += frame
        pieceSamples += frame.size
        silentSamples = if (voice) 0 else silentSamples + frame.size
        return when {
            silentSamples >= samples(config.speechPauseMs) -> cut(last = true)
            pieceSamples >= samples(config.speechPieceMaxMs) -> cut(last = false)
            else -> null
        }
    }

    /** The microphone is closing: whatever was being said is handed over as it is. */
    fun finish(): Piece? = (if (speaking) cut(last = true) else null).also { reset() }

    fun reset() {
        speaking = false
        before.clear(); beforeSamples = 0
        piece.clear(); pieceSamples = 0
        voiceSamples = 0; silentSamples = 0
    }

    private fun cut(last: Boolean): Piece {
        val all = ShortArray(pieceSamples)
        var at = 0
        piece.forEach { it.copyInto(all, at); at += it.size }
        val wasSpeaking = !last
        piece.clear(); pieceSamples = 0; silentSamples = 0
        if (last) { speaking = false; voiceSamples = 0 } else speaking = wasSpeaking
        return Piece(all, last)
    }
}

/** A loudness detector, for a phone on which the real voice detector's file is missing. */
class LoudnessDetector {
    private var noise = 200.0
    fun hasVoice(frame: ShortArray): Boolean {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val loud = kotlin.math.sqrt(sum / frame.size.coerceAtLeast(1))
        val voice = loud > noise * 3 && loud > 300
        // The room's own noise is followed quickly down and slowly up.
        noise = if (loud < noise) noise * 0.9 + loud * 0.1 else noise * 0.998 + loud * 0.002
        return voice
    }
}

/** What the user chose: 5 seconds, 10 seconds, or never. */
enum class AutoSend(val seconds: Int?) { OFF(null), AFTER_5(5), AFTER_10(10) }

/**
 * One message being dictated: the text so far, and when it may go out by itself. It never goes out
 * by itself once the user has touched it, or while nobody is chosen as the receiver.
 */
class Dictation(private val autoSend: AutoSend, before: String = "") {
    var text = before
        private set
    /** The user typed or changed something. From then on only they can send it. */
    var touched = false
        private set
    /** Words the speech model was unsure of, as ranges in [text]. */
    var unsure: List<IntRange> = emptyList()
        private set
    /** Once the user has changed the text it is theirs, and late words must not land in it. */
    private var edited = false
    private var quietSinceMs: Long? = null
    private var pending = 0
    private var speaking = false

    /** A piece of speech was handed to the speech model. */
    fun onPieceStarted() { pending++ }

    fun onVoice(isSpeaking: Boolean, nowMs: Long) {
        if (isSpeaking == speaking) return
        speaking = isSpeaking
        quietSinceMs = if (isSpeaking) null else nowMs
    }

    /** [heard] is empty when the piece was only noise. Pieces come back in the order they went out. */
    fun onPieceHeard(heard: String, unsureInHeard: List<IntRange>, nowMs: Long) {
        pending = (pending - 1).coerceAtLeast(0)
        val words = heard.trim()
        if (words.isEmpty() || edited) return
        val shift = heard.indexOf(words)
        val start = if (text.isEmpty()) 0 else text.length + 1
        text = if (text.isEmpty()) words else "$text $words"
        unsure = unsure + unsureInHeard.map { (it.first - shift + start)..(it.last - shift + start) }.filter { it.first >= start && it.last < text.length }
        // The countdown starts where the user can already see what would be sent.
        if (!speaking) quietSinceMs = nowMs
    }

    /** The user put a finger on the text. The microphone closes, and nothing is sent by itself any more. */
    fun onTouched() { touched = true }

    /** Someone was just chosen as the receiver. The user sees the countdown from its start. */
    fun onReceiverChosen(nowMs: Long) { if (quietSinceMs != null) quietSinceMs = nowMs }

    fun onEdited(newText: String) {
        touched = true
        edited = true
        text = newText
        unsure = emptyList()
    }

    /** Milliseconds until it goes out by itself, or null when it will not. */
    fun sendsInMs(receiverChosen: Boolean, nowMs: Long): Long? {
        val wait = autoSend.seconds ?: return null
        val since = quietSinceMs ?: return null
        if (touched || !receiverChosen || speaking || pending > 0 || text.isBlank()) return null
        return (since + wait * 1_000L - nowMs).coerceAtLeast(0)
    }
}
