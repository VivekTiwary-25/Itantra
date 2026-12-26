package com.chmod777.itantra.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.chmod777.itantra.SAMPLE_RATE_HZ
import com.chmod777.itantra.rules.LoudnessDetector
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SpeechCutter
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/** Where sound comes from: 16,000 Hz, 16 bit, one channel. */
internal interface SoundSource {
    /** False when it cannot be used now. */
    fun start(): Boolean
    /** Waits for sound like [AudioRecord.read]. Below zero when it broke. */
    fun read(into: ShortArray, offset: Int, count: Int): Int
    fun stop()
}

internal class PhoneMicrophone(private val from: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION) : SoundSource {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission") // The caller has asked. Without it the recorder is not initialised, which is checked.
    override fun start(): Boolean {
        val least = AudioRecord.getMinBufferSize(SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val next = runCatching {
            AudioRecord(
                from, SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                // Half a second, so that nothing is lost while the phone is busy.
                maxOf(least, SAMPLE_RATE_HZ),
            )
        }.getOrNull() ?: return false
        if (next.state == AudioRecord.STATE_INITIALIZED) runCatching { next.startRecording() }
        if (next.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            next.release()
            return false
        }
        record = next
        return true
    }

    override fun read(into: ShortArray, offset: Int, count: Int) = record?.read(into, offset, count) ?: -1

    override fun stop() {
        record?.let { runCatching { it.stop() }; it.release() }
        record = null
    }
}

/**
 * The microphone, open until it is closed. It hands over each piece of speech at the pause after it
 * and goes on listening. Sound lives only in memory and only until it has become text.
 *
 * The listener is called on the microphone's own thread.
 */
internal class OpenMicrophone(
    private val context: Context,
    /** True while this phone itself makes a sound. What the microphone hears then is thrown away. */
    private val hearsItself: () -> Boolean,
    private val listener: Listener,
    private val source: SoundSource = PhoneMicrophone(),
    private val config: PlanConfig = PlanConfig.DEFAULT,
) {
    interface Listener {
        fun onSpeaking(speaking: Boolean)
        fun onPiece(samples: ShortArray)
        /** Another app took the microphone, or it does not work. */
        fun onMicrophoneLost()
    }

    @Volatile private var open = false
    private var thread: Thread? = null

    fun start(): Boolean {
        if (!source.start()) return false
        open = true
        thread = Thread(::listen, "itantra-mic").also { it.start() }
        return true
    }

    /** Whatever was being said is handed over before this returns. */
    fun stop() {
        open = false
        thread?.join(1_000)
        thread = null
    }

    private fun listen() {
        val cutter = SpeechCutter(config, SAMPLE_RATE_HZ)
        val detector = VoiceDetector.create(context)
        var speaking = false
        fun tell(now: Boolean) {
            if (now == speaking) return
            speaking = now
            listener.onSpeaking(now)
        }
        try {
            val buffer = ShortArray(FRAME)
            var filled = 0
            while (open) {
                val read = source.read(buffer, filled, FRAME - filled)
                if (read < 0) {
                    listener.onMicrophoneLost()
                    break
                }
                filled += read
                if (filled < FRAME) continue
                filled = 0
                if (hearsItself()) {
                    cutter.reset()
                    detector.reset()
                    tell(false)
                    continue
                }
                val frame = buffer.copyOf()
                val piece = cutter.onFrame(frame, detector.hasVoice(frame))
                // First the piece, then the pause: nothing may look finished while words are still on their way.
                piece?.let { listener.onPiece(it.samples) }
                tell(cutter.speaking)
            }
            cutter.finish()?.let { listener.onPiece(it.samples) }
            tell(false)
        } finally {
            source.stop()
            detector.close()
        }
    }

    private companion object { const val FRAME = 512 }
}

/** Is there a voice in this frame? */
internal interface VoiceDetector {
    fun hasVoice(frame: ShortArray): Boolean
    fun reset()
    fun close()

    companion object {
        /** Silero's detector, or plain loudness when its file is not in the app. */
        fun create(context: Context): VoiceDetector = runCatching { Silero(context) }.getOrElse {
            Log.w("ITANTRA_MIC", "no voice detector: ${it.message}")
            Loudness()
        }
    }

    private class Loudness : VoiceDetector {
        private var detector = LoudnessDetector()
        override fun hasVoice(frame: ShortArray) = detector.hasVoice(frame)
        override fun reset() = Unit
        override fun close() = Unit
    }

    private class Silero(context: Context) : VoiceDetector {
        // sherpa-onnx ends the whole process when a model file is missing, so this looks first.
        private val vad = context.assets.open(FILE).close().let {
            Vad(context.assets, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = FILE), sampleRate = SAMPLE_RATE_HZ))
        }
        private var heard = false

        override fun hasVoice(frame: ShortArray): Boolean {
            val chance = vad.compute(FloatArray(frame.size) { frame[it] / 32768f })
            // Harder to start than to go on, or every word would flicker.
            heard = chance >= if (heard) GO_ON else START
            return heard
        }

        override fun reset() {
            vad.reset()
            heard = false
        }

        override fun close() = vad.release()

        private companion object {
            const val FILE = "silero_vad.onnx"
            const val START = 0.5f
            const val GO_ON = 0.35f
        }
    }
}
