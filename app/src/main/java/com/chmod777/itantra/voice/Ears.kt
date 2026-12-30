package com.chmod777.itantra.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.chmod777.itantra.LATENCY_TAG
import com.chmod777.itantra.SAMPLE_RATE_HZ
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.ui.app.CaptureSession
import com.chmod777.itantra.ui.app.heardNothing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import speech.SecondTry
import speech.SpeechNotLoaded

/**
 * The open microphone with the speech model behind it, for dictation and for a live session. One
 * user at a time. Pieces come back as text in the order they were spoken. Main thread only.
 */
internal object Ears {
    interface Owner {
        fun onSpeaking(speaking: Boolean)
        /** Something was said and is being turned into text. */
        fun onPieceStarted()
        /** [text] is empty when it was only noise. */
        fun onPiece(text: String)
        /** Someone clearly spoke, but no text came of it. An empty [onPiece] follows. */
        fun onSpeechMissed() = Unit
        fun onMicrophoneLost()
        /** There is no memory for the speech model. [onPiece] still follows, without a text. */
        fun onNoMemory()
    }

    private class Spoken(val samples: ShortArray, val language: String, val owner: Owner)

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pieces = Channel<Spoken>(Channel.UNLIMITED)
    private var microphone: OpenMicrophone? = null
    private var owner: Owner? = null

    /** Replaced by a recording in tests. */
    var newSource: () -> SoundSource = ::PhoneMicrophone

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (spoken in pieces) {
                val started = SystemClock.elapsedRealtime()
                val text = runCatching { CaptureSession.written(CaptureSession.speech.transcribe(spoken.samples, spoken.language), spoken.language) }
                    .onFailure { Log.e(LATENCY_TAG, "piece failed lang=${spoken.language}", it) }
                    .onFailure { if (it is SpeechNotLoaded) withContext(Dispatchers.Main) { spoken.owner.onNoMemory() } }.getOrDefault("")
                NetworkingRuntime.metrics.record(
                    "piece_heard", mapOf("lang" to spoken.language, "audio_ms" to spoken.samples.size / 16, "took_ms" to SystemClock.elapsedRealtime() - started, "chars" to text.length),
                )
                val nothing = heardNothing(text)
                val missed = nothing && SecondTry.hasSpeech(FloatArray(spoken.samples.size) { spoken.samples[it] / 32768f }, SAMPLE_RATE_HZ)
                withContext(Dispatchers.Main) {
                    if (missed) spoken.owner.onSpeechMissed()
                    spoken.owner.onPiece(if (nothing) "" else text)
                }
            }
        }
    }

    fun open(context: Context, language: String, by: Owner): Boolean {
        close()
        val next = OpenMicrophone(
            context.applicationContext, AlertCenter::hearsItself,
            object : OpenMicrophone.Listener {
                override fun onSpeaking(speaking: Boolean) { main.launch(Dispatchers.Main) { by.onSpeaking(speaking) } }
                override fun onPiece(samples: ShortArray) {
                    main.launch(Dispatchers.Main) {
                        by.onPieceStarted()
                        pieces.trySend(Spoken(samples, language, by))
                    }
                }
                override fun onMicrophoneLost() {
                    main.launch(Dispatchers.Main) {
                        if (owner === by) close()
                        by.onMicrophoneLost()
                    }
                }
            },
            SteadySource(SystemClock::elapsedRealtime, newSource()),
        )
        if (!next.start()) return false
        microphone = next
        owner = by
        return true
    }

    /** What was being said still comes back as text. */
    fun close(by: Owner? = null) {
        if (by != null && owner !== by) return
        val old = microphone ?: return
        microphone = null
        owner = null
        old.stop()
    }
}
