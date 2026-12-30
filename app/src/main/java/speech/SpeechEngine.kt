package speech


import android.content.Context
import com.chmod777.itantra.TtsHelper
import java.io.File
import java.io.RandomAccessFile

/**
 * S10 — Lane 1 talks to exactly these two functions.
 * No sherpa-onnx types, no model paths, no internals leak out.
 */
class SpeechEngine(context: Context) {

    private val recognizerManager = SpeechRecognizerManager(context)
    internal val ttsHelper = TtsHelper(context)

    /** Names to expect in English speech, asked for at every recording. Null: none. They stay on the phone and out of every log. */
    fun expectNames(names: () -> List<String>?, onLoaded: (ok: Boolean, tookMs: Long) -> Unit) {
        recognizerManager.names = names
        recognizerManager.onHints = onLoaded
    }

    /** Told when a recording gave no text at first. Never a text. */
    fun onSecondTry(told: (language: String, tried: Boolean, success: Boolean, tookMs: Long, audioMs: Long) -> Unit) {
        recognizerManager.onSecondTry = told
    }

    fun forgetNameTrouble() = recognizerManager.forgetHintTrouble()
    internal fun forgetEarlyTrouble() = recognizerManager.forgetEarlyTrouble()

    /** Loading early, and what it does. [languages]: the chosen one first, none when nothing is to be loaded now. */
    internal fun loadEarly(
        languages: () -> List<String>,
        speaking: () -> Boolean,
        away: () -> Boolean,
        onLoaded: (kind: String, language: String, tookMs: Long, cores: Int, models: Int, by: String) -> Unit,
        onWritten: (language: String, audioMs: Long, tookMs: Long, cores: Int, models: Int) -> Unit,
        onMemory: (state: String, freeMb: Long, early: Boolean, why: String, peakMb: Long?) -> Unit,
    ) {
        recognizerManager.speaking = speaking
        recognizerManager.away = away
        recognizerManager.onLoaded = onLoaded
        recognizerManager.onWritten = onWritten
        recognizerManager.onMemory = onMemory
        recognizerManager.languages = languages
    }

    /** The two switches: "Load speech at start" and "High performance". */
    internal fun setSpeed(early: Boolean, fast: Boolean) = recognizerManager.setSpeed(early, fast)

    /** The front, the language or the files have changed. Returns at once. */
    internal fun prepare() = recognizerManager.prepare()
    internal fun memoryIsLow(what: SpeechMemory.LetGo) = recognizerManager.memoryIsLow(what)
    /** Both languages were wanted in memory, and only one has room. */
    internal val oneKept get() = recognizerManager.oneKept

    fun transcribe(wavFilePath: String, languageCode: String): String {
        val (samples, sampleRate) = readWavAsFloatArray(wavFilePath)
        return recognize(samples, sampleRate, languageCode)
    }

    /** A piece of speech straight from the microphone, at 16,000 Hz. */
    fun transcribe(samples: ShortArray, languageCode: String): String =
        recognize(FloatArray(samples.size) { samples[it] / 32768.0f }, 16_000, languageCode)

    /** One at a time: changing the language frees the model that another thread may be using. Throws [SpeechNotLoaded]. */
    internal fun recognize(samples: FloatArray, sampleRate: Int, languageCode: String): String = recognizerManager.sentence {
        recognizerManager.recognizeAudio(
            samples = samples,
            sampleRate = sampleRate,
            language = languageCode
        )
    }

    fun speak(text: String, languageCode: String) {
        ttsHelper.speak(text, languageCode)
    }

    /** Loads the voice ahead of the first sentence. Blocks for some seconds. */
    fun prepareVoice(languageCode: String) = ttsHelper.prepare(languageCode)

    /** Safe from any thread, also while [speak] is running. */
    fun stopSpeaking() = ttsHelper.stopSpeaking()

    /** True only while a voice can really be heard. */
    val audible: Boolean get() = ttsHelper.audible
    val lastAudibleMs: Long get() = ttsHelper.lastAudibleMs

    /** True when [languageCode] has a real voice, as opposed to one Speech can only transcribe. */
    fun canSpeak(languageCode: String): Boolean = ttsHelper.isSupported(languageCode)

    /** False when [languageCode] has no speech model on this phone (e.g. IndicConformer files missing). */
    fun canTranscribe(languageCode: String): Boolean = recognizerManager.hasModel(languageCode)

    fun release() {
        recognizerManager.release()
        ttsHelper.release()
    }

    // ---- Internal: read a 16kHz mono 16-bit PCM WAV file into a FloatArray ----
    private fun readWavAsFloatArray(path: String): Pair<FloatArray, Int> {
        val file = File(path)
        RandomAccessFile(file, "r").use { raf ->
            // Standard WAV header is 44 bytes; sample rate is at byte offset 24
            val header = ByteArray(44)
            raf.readFully(header)

            val sampleRate =
                (header[24].toInt() and 0xff) or
                        ((header[25].toInt() and 0xff) shl 8) or
                        ((header[26].toInt() and 0xff) shl 16) or
                        ((header[27].toInt() and 0xff) shl 24)

            val dataSize = (file.length() - 44).toInt()
            val audioBytes = ByteArray(dataSize)
            raf.readFully(audioBytes)

            // Convert 16-bit little-endian PCM to normalized floats
            val sampleCount = dataSize / 2
            val samples = FloatArray(sampleCount)
            for (i in 0 until sampleCount) {
                val low = audioBytes[i * 2].toInt() and 0xff
                val high = audioBytes[i * 2 + 1].toInt()
                val sample = (high shl 8) or low
                samples[i] = sample / 32768.0f
            }

            return Pair(samples, sampleRate)
        }
    }
}