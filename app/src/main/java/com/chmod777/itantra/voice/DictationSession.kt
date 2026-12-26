package com.chmod777.itantra.voice

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.chmod777.itantra.rules.AutoSend
import com.chmod777.itantra.rules.Dictation
import com.chmod777.itantra.ui.app.CaptureError
import com.chmod777.itantra.ui.app.CaptureSession

/** One message being spoken. The composer shows it, and sends it when [sendsInMs] reaches zero. Main thread only. */
internal object DictationSession : Ears.Owner {
    private var dictation = Dictation(AutoSend.OFF)

    /** Goes up with every change, so that the screen draws again. */
    var changes by mutableStateOf(0)
        private set
    var listening by mutableStateOf(false)
        private set
    var speaking by mutableStateOf(false)
        private set
    /** Pieces that are still being turned into text. */
    var working by mutableStateOf(0)
        private set
    var error by mutableStateOf<CaptureError?>(null)

    val text: String get() = dictation.text
    val unsure: List<IntRange> get() = dictation.unsure
    /** Where the next words go in, right after the last ones. */
    val cursor: Int get() = dictation.cursor
    val touched: Boolean get() = dictation.touched
    /** The text on the screen comes from here, until the user changes it, sends it or throws it away. */
    var active by mutableStateOf(false)
        private set

    /** Starts listening. The words go into [draft] in place of [selection]: an empty one is the cursor. */
    fun start(context: Context, language: String, autoSend: AutoSend, draft: String = "", selection: IntRange = draft.length until draft.length) {
        begin(Dictation(autoSend, draft.take(selection.first), draft.drop(selection.last + 1), draft.substring(selection)))
        active = true
        if (!CaptureSession.speech.canTranscribe(language)) {
            error = CaptureSession.missingModel()
            return
        }
        // Said first, so that a live session lets go of the microphone.
        listening = true
        LiveSession.updateMicrophone()
        if (Ears.open(context, language, this)) return CaptureSession.microphoneOpen(true)
        listening = false
        LiveSession.updateMicrophone()
        error = CaptureError.MIC_LOST
    }

    /** Words that came from holding the button. The microphone is closed already. */
    fun spoken(text: String, autoSend: AutoSend) {
        begin(Dictation(autoSend))
        active = true
        dictation.onPieceStarted()
        dictation.onPieceHeard(text, emptyList(), SystemClock.elapsedRealtime())
        changes++
    }

    private fun begin(next: Dictation) {
        stop()
        working = 0
        error = null
        active = false
        dictation = next
        changes++
    }

    /** Closes the microphone. What was just being said still arrives. */
    fun stop() {
        if (!listening) return
        listening = false
        speaking = false
        Ears.close(this)
        CaptureSession.microphoneOpen(false)
        LiveSession.updateMicrophone()
    }

    /** A finger on the text. */
    fun touch() {
        stop()
        if (dictation.touched) return
        dictation.onTouched()
        changes++
    }

    fun edited(text: String) {
        active = false
        dictation.onEdited(text)
        stop()
        changes++
    }

    /** The message was sent or thrown away. */
    fun clear() = begin(Dictation(AutoSend.OFF))

    fun receiverChosen() = dictation.onReceiverChosen(SystemClock.elapsedRealtime())

    fun sendsInMs(receiverChosen: Boolean): Long? = dictation.sendsInMs(receiverChosen, SystemClock.elapsedRealtime())

    override fun onSpeaking(speaking: Boolean) {
        this.speaking = speaking && listening
        dictation.onVoice(speaking, SystemClock.elapsedRealtime())
        changes++
    }

    override fun onPieceStarted() {
        working++
        dictation.onPieceStarted()
    }

    override fun onPiece(text: String) {
        // From a message that has been sent or thrown away since.
        if (working == 0) return
        working--
        dictation.onPieceHeard(text, emptyList(), SystemClock.elapsedRealtime())
        changes++
    }

    override fun onMicrophoneLost() {
        listening = false
        speaking = false
        CaptureSession.microphoneOpen(false)
        LiveSession.updateMicrophone()
        error = CaptureError.MIC_LOST
    }
}
