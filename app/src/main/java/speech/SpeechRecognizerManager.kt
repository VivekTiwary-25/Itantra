package speech

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File

class SpeechRecognizerManager(private val context: Context) {

    // Languages served by IndicConformer. English has a model of its own.
    private val indicConformerLanguages = setOf("hi", "gu", "mr", "ta", "te", "or", "bn", "kn", "ml")

    private val ctcLanguages = setOf("kn")

    private val indicConformerDir = File(context.filesDir, INDIC_CONFORMER_DIR_NAME)

    private var currentModelKey = ""
    private var recognizer: OfflineRecognizer? = null

    // IndicConformer wrappers are per language (each one is a thin graph over the shared encoder
    // weights), so switching language means a new recognizer; the same language reuses it.
    private fun modelKeyFor(language: String): String = when {
        language == "en" -> "en"
        language in indicConformerLanguages -> "ic-$language"
        else -> ""
    }

    /** What one language needs: a vocabulary, the weights it shares with others, and the parts of one of the two decoders. */
    private class ModelFiles(val tokens: File, val weights: File?, val parts: List<File>, val transducer: Boolean) {
        val all get() = parts + tokens + listOfNotNull(weights)
        val complete get() = all.all { it.isFile }
    }

    /**
     * RNN-T where it was measured to be better than CTC on the same recordings, which is every language
     * but Kannada. CTC also serves a phone that still has only the older files.
     */
    private fun indicConformerFiles(language: String): ModelFiles {
        val tokens = File(indicConformerDir, "languages/$language/tokens.txt")
        val weights = File(indicConformerDir, "shared/encoder.weights.bin")
        val ctc = ModelFiles(tokens, weights, listOf(File(indicConformerDir, "$language.onnx")), transducer = false)
        if (language in ctcLanguages) return ctc
        val parts = listOf("rnnt-encoder.onnx", "rnnt-decoder.int8.onnx", "$language-joiner.int8.onnx").map { File(indicConformerDir, it) }
        return ModelFiles(tokens, weights, parts, transducer = true).takeIf { it.complete || !ctc.complete } ?: ctc
    }

    /** Parakeet, 110 million parameters. Measured against Whisper tiny.en on the same recordings, it makes far fewer mistakes. */
    private val englishFiles = File(context.filesDir, "parakeet-en").let { dir ->
        ModelFiles(File(dir, "tokens.txt"), null, listOf("encoder", "decoder", "joiner").map { File(dir, "$it.int8.onnx") }, transducer = true)
    }

    private val whisperFiles = listOf("tiny.en-encoder.int8.onnx", "tiny.en-decoder.int8.onnx", "tiny.en-tokens.txt")
    /** The engine ends the whole app when a file is missing, so it is never asked to try. */
    private val hasWhisper by lazy { context.assets.list("").orEmpty().toSet().containsAll(whisperFiles) }

    /**
     * True when the files for [language] are on the phone. An IndicConformer language is false until
     * its files are unpacked. Lets the app tell "no model" apart from "heard nothing".
     */
    fun hasModel(language: String): Boolean = when (modelKeyFor(language)) {
        "" -> false
        "en" -> englishFiles.complete || hasWhisper
        else -> indicConformerFiles(language).complete
    }

    private fun getRecognizer(language: String): OfflineRecognizer? {
        val modelKey = modelKeyFor(language)
        if (modelKey.isEmpty()) {
            Log.e(PERF_TAG, "no speech model for language=$language")
            return null
        }

        // Reuse the currently loaded model
        if (recognizer != null && currentModelKey == modelKey) {
            return recognizer!!
        }

        // Release previous model before loading another (two IndicConformer sessions would need ~2x RAM)
        recognizer?.release()
        recognizer = null
        currentModelKey = ""

        // Read from the app's private files folder by absolute path (no assetManager). Only Whisper is read out of the APK.
        var assetManager: android.content.res.AssetManager? = context.assets
        val modelConfig = if (modelKey == "en" && !englishFiles.complete) {
            if (!hasWhisper) {
                Log.e(PERF_TAG, "this build has no English speech model")
                return null
            }
            OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = "tiny.en-encoder.int8.onnx",
                    decoder = "tiny.en-decoder.int8.onnx",
                    language = "en",
                    task = "transcribe"
                ),
                tokens = "tiny.en-tokens.txt",
                modelType = "whisper",
                numThreads = 2,
                provider = "cpu"
            )
        } else {
            assetManager = null
            val files = if (modelKey == "en") englishFiles else indicConformerFiles(language)
            val missing = files.all.filterNot { it.isFile }
            if (missing.isNotEmpty()) {
                Log.e(PERF_TAG, "speech files missing for language=$language: $missing")
                return null
            }
            val paths = files.parts.map { it.absolutePath }
            if (files.transducer) OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = paths[0], decoder = paths[1], joiner = paths[2]),
                tokens = files.tokens.absolutePath,
                modelType = "nemo_transducer",
                numThreads = 2,
                provider = "cpu"
            ) else OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = paths[0]),
                tokens = files.tokens.absolutePath,
                numThreads = 2,
                provider = "cpu"
            )
        }

        // PERF-INSTRUMENTATION (temporary): model construction cost, first load vs reuse.
        val loadStartMs = SystemClock.elapsedRealtime()
        recognizer = OfflineRecognizer(
            assetManager = assetManager,
            config = OfflineRecognizerConfig(modelConfig = modelConfig)
        )
        Log.d(PERF_TAG, "model load key=$modelKey deltaMs=${SystemClock.elapsedRealtime() - loadStartMs}")

        currentModelKey = modelKey

        return recognizer!!
    }

    fun recognizeAudio(
        samples: FloatArray,
        sampleRate: Int,
        language: String
    ): String {

        // PERF-INSTRUMENTATION (temporary): splits model-load cost from decode cost and
        // records audio duration so real-time factor can be computed from logcat alone.
        val audioMs = if (sampleRate > 0) samples.size * 1000L / sampleRate else 0L
        val getStartMs = SystemClock.elapsedRealtime()
        // No model (unsupported language or IndicConformer files not pushed): empty text, the
        // editor still opens and the user can type.
        val currentRecognizer = getRecognizer(language) ?: return ""
        val loadMs = SystemClock.elapsedRealtime() - getStartMs
        val stream = currentRecognizer.createStream()

        try {
            val decodeStartMs = SystemClock.elapsedRealtime()
            stream.acceptWaveform(
                samples,
                sampleRate = sampleRate
            )

            currentRecognizer.decode(stream)

            val text = currentRecognizer.getResult(stream).text
            val decodeMs = SystemClock.elapsedRealtime() - decodeStartMs
            Log.d(
                PERF_TAG,
                "decode lang=$language audioMs=$audioMs loadMs=$loadMs decodeMs=$decodeMs " +
                    "rtf=${if (audioMs > 0) decodeMs.toDouble() / audioMs else -1.0} textLen=${text.length}"
            )
            return text

        } finally {
            stream.release()
        }
    }

    fun release() {
        recognizer?.release()
        recognizer = null
        currentModelKey = ""
    }

    companion object {
        // PERF-INSTRUMENTATION (temporary): remove with the perf-measurement pass.
        private const val PERF_TAG = "ITANTRA_PERF_STT"

        // Where the IndicConformer files are unpacked to (docs/SPEECH_FILES.md).
        const val INDIC_CONFORMER_DIR_NAME = "indicconformer"

    }
}
