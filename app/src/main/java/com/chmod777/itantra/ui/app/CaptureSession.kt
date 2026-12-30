package com.chmod777.itantra.ui.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.chmod777.itantra.speechtext.DigitWriter
import com.chmod777.itantra.LATENCY_TAG
import com.chmod777.itantra.PcmRecorder
import com.chmod777.itantra.WAV_HEADER_SIZE
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.voice.PhoneMicrophone
import android.media.MediaRecorder
import com.chmod777.itantra.voice.LiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import speech.SpeechEngine
import speech.SpeechFiles
import speech.SpeechNotLoaded
import speech.SpeechSetup
import java.io.File

/** A finished take, waiting for whichever composition is on screen to pick it up. */
internal data class Transcript(val text: String, val languageCode: String, val source: String)

/**
 * The microphone, the recognizer and any transcription in flight, owned by the process rather
 * than by a composition.
 *
 * This exists because of a crash. The recognizer used to be created with `remember` and released
 * from a `DisposableEffect`, and the transcription ran in `rememberCoroutineScope`. Rotating the
 * phone during a decode therefore released the native recognizer while `OfflineRecognizer.decode`
 * was still inside it on a worker thread:
 *
 *     Fatal signal 11 (SIGSEGV), fault addr 0x798, tid (DefaultDispatch)
 *     #03 Java_com_k2fsa_sherpa_onnx_OfflineRecognizer_decode
 *     #13 speech.SpeechRecognizerManager.recognizeAudio
 *     #21 AppState$startTranscription$1$text$1.invokeSuspend
 *
 * Cancelling the coroutine could never have helped: the thread is inside a JNI call that does not
 * check for interruption, so the only fix is for nothing to free the recognizer underneath it.
 * Here the engine is created once on the application context and never released before the
 * process ends, and the work runs in a scope that no screen can cancel. The transcript lands in
 * [pending] and waits there, so a take survives a recreation instead of being dropped.
 *
 * Keeping the models loaded between screens is a cost worth naming: they stay in memory for the
 * life of the process. It is also a gain — a model load is 1.3 s to 3.7 s on this phone, and
 * before this change every rotation paid it again.
 *
 * Nothing in `speech/` changes; this only decides who owns it and for how long.
 */
internal object CaptureSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var speechOrNull: SpeechEngine? = null
    private var recorderOrNull: PcmRecorder? = null
    private var fileOrNull: File? = null

    /** Safe to call on every composition; the second call onwards does nothing. */
    fun attach(context: Context) {
        if (speechOrNull != null) return
        val app = context.applicationContext
        val file = File(app.filesDir, "recording.wav")
        fileOrNull = file
        recorderOrNull = PcmRecorder(file) { PhoneMicrophone(MediaRecorder.AudioSource.MIC) }
        speechOrNull = SpeechEngine(app).also { engine ->
            engine.expectNames({ if (Experiments.nameHints.on.value) NetworkingRuntime.database.all().map { it.localName } else null }) { ok, tookMs ->
                NetworkingRuntime.metrics.record("name_hints", mapOf("ok" to ok, "took_ms" to tookMs))
            }
            engine.onSecondTry { language, tried, success, tookMs, audioMs ->
                NetworkingRuntime.metrics.record("second_try", mapOf("lang" to language, "on" to tried, "success" to success, "took_ms" to tookMs, "audio_ms" to audioMs))
            }
            scope.launch { Experiments.nameHints.on.drop(1).collect { engine.forgetNameTrouble(); engine.prepare() } }
            SpeechAhead.start(app, engine, scope)
        }
    }

    internal fun missingModel() = when (SpeechSetup.state.value) {
        SpeechFiles.State.Waiting, is SpeechFiles.State.Copying -> CaptureError.MODEL_NOT_READY
        else -> CaptureError.MODEL_MISSING
    }

    val speech: SpeechEngine get() = requireNotNull(speechOrNull) { "CaptureSession.attach not called" }
    val recorder: PcmRecorder get() = requireNotNull(recorderOrNull) { "CaptureSession.attach not called" }
    val recordingFile: File get() = requireNotNull(fileOrNull) { "CaptureSession.attach not called" }

    /** Since when the microphone is open, or null. Other sounds wait, because it would record them. */
    @Volatile var dictatingSinceMs: Long? = null
        private set

    /** The microphone belongs to a take that is being held, or that waits for the end of its last word. */
    var busy = false
        private set
    private var held = false

    /** The microphone gives real sound, and the button is still held. Only now is it time to speak. */
    var hearing by mutableStateOf(false)
        private set
    private var takes = 0

    fun startRecording() {
        busy = true
        held = true
        hearing = false
        LiveSession.updateMicrophone()
        microphoneOpen(true)
        val take = ++takes
        val pressed = SystemClock.elapsedRealtime()
        recorder.start(
            onReady = {
                val tookMs = SystemClock.elapsedRealtime() - pressed
                Log.d(LATENCY_TAG, "[HOLD] first sound after $tookMs ms")
                scope.launch(Dispatchers.Main) {
                    NetworkingRuntime.metrics.record("hold_ready", mapOf("ms" to tookMs))
                    if (take == takes && held) hearing = true
                }
            },
            onEnd = { scope.launch(Dispatchers.Main) { if (take == takes) released() } },
        )
    }

    /** The microphone stays open for the end of the last word, and then closes by itself. */
    fun stopRecording() {
        held = false
        hearing = false
        recorder.stop()
    }

    private fun released() {
        hearing = false
        busy = false
        microphoneOpen(false)
        LiveSession.updateMicrophone()
    }

    fun microphoneOpen(open: Boolean) {
        if (open == (dictatingSinceMs != null)) return
        dictatingSinceMs = if (open) SystemClock.elapsedRealtime() else null
        AlertCenter.onDictationChanged()
    }

    var isTranscribing by mutableStateOf(false)
        private set

    /** Shown by Home and Hands-free. Here rather than in the screen, so a recreation keeps it. */
    var captureError by mutableStateOf<CaptureError?>(null)

    /** The last finished take nobody has taken yet. */
    var pending by mutableStateOf<Transcript?>(null)
        private set

    fun takePending(): Transcript? = pending?.also { pending = null }

    fun discardRecording() {
        runCatching { fileOrNull?.takeIf { it.exists() }?.outputStream()?.close() }
    }

    private val writers = java.util.concurrent.ConcurrentHashMap<String, DigitWriter>()

    /** What was heard, with phone numbers, amounts and times as digits. */
    fun written(text: String, languageCode: String): String = writers.getOrPut(languageCode) { DigitWriter(languageCode) }.write(text)

    /**
     * Runs the recognizer over the take just recorded. [micGranted] only decides which message an
     * empty file earns: no samples with the microphone off is a blocked microphone, and no
     * samples with it on is a hold too short to catch anything.
     */
    fun transcribe(source: String, languageCode: String, micGranted: Boolean) {
        if (isTranscribing) return
        val file = fileOrNull ?: return
        captureError = null
        isTranscribing = true
        val releaseElapsedMs = SystemClock.elapsedRealtime()
        Log.d(LATENCY_TAG, "[$source] release t=$releaseElapsedMs")
        ItantraNetwork.recordProductTiming("product_speech_end", mapOf("source" to source))
        scope.launch {
            recorder.await()
            if (file.length() <= WAV_HEADER_SIZE) {
                captureError = if (micGranted) CaptureError.NOTHING_HEARD else CaptureError.MIC_BLOCKED
                isTranscribing = false
                return@launch
            }
            val text = try {
                written(speech.transcribe(file.absolutePath, languageCode), languageCode)
            } catch (e: Throwable) {
                Log.e(LATENCY_TAG, "[$source] transcribe failed lang=$languageCode", e)
                captureError = if (e is SpeechNotLoaded) CaptureError.NO_MEMORY else CaptureError.TRANSCRIBE_FAILED
                isTranscribing = false
                return@launch
            }
            val readyElapsedMs = SystemClock.elapsedRealtime()
            Log.d(
                LATENCY_TAG,
                "[$source] transcript ready deltaMs=${readyElapsedMs - releaseElapsedMs} " +
                    "wavBytes=${file.length()}"
            )
            ItantraNetwork.recordProductTiming("product_transcript_ready", mapOf("source" to source))
            if (heardNothing(text)) {
                // An empty result has two causes that look the same on screen: silence, or no
                // model on the phone for this language. Only the second needs the models put back.
                val modelMissing = !speech.canTranscribe(languageCode)
                Log.d(LATENCY_TAG, "[$source] nothing heard, modelMissing=$modelMissing raw=${text.take(32)}")
                captureError = if (modelMissing) missingModel() else CaptureError.NOTHING_HEARD
                discardRecording()
                isTranscribing = false
                return@launch
            }
            pending = Transcript(text = text, languageCode = languageCode, source = source)
            isTranscribing = false
        }
    }
}
