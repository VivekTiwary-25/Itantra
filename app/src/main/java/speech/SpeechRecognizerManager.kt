package speech

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.chmod777.itantra.speechtext.NameHints
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File

class SpeechRecognizerManager(private val context: Context) {

    // Languages served by IndicConformer. English has a model of its own.
    private val indicConformerLanguages = setOf("hi", "gu", "mr", "ta", "te", "or", "bn", "kn", "ml")

    private val ctcLanguages = setOf("kn")

    private val indicConformerDir = File(context.filesDir, INDIC_CONFORMER_DIR_NAME)

    private var currentModelKey = ""
    private var recognizer: OfflineRecognizer? = null

    /** The names in the user's contacts, asked anew for every recording. Null: hints are switched off. */
    @Volatile var names: () -> List<String>? = { null }
    /** Tells how hints went when the model was loaded with them: whether they work, and how long loading took. Never a name. */
    @Volatile var onHints: (ok: Boolean, tookMs: Long) -> Unit = { _, _ -> }
    private val hintGuard = HintGuard(File(context.filesDir, "name-hints/trying"), runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString() }.getOrDefault(""))
    private var hintsLoaded = false
    private var hintsProven = false

    /** The switch was used. Whatever went wrong before is tried again. */
    fun forgetHintTrouble() = hintGuard.forget()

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

    /** Parakeet, 110 million parameters. On a real phone, with everyday sentences in Indian accents, it made a third of the mistakes of Whisper tiny.en, in a third of the time. */
    private val englishFiles = File(context.filesDir, "parakeet-en").let { dir ->
        ModelFiles(File(dir, "tokens.txt"), null, listOf("encoder", "decoder", "joiner").map { File(dir, "$it.int8.onnx") }, transducer = true)
    }

    /**
     * True when the files for [language] are on the phone. An IndicConformer language is false until
     * its files are unpacked. Lets the app tell "no model" apart from "heard nothing".
     */
    fun hasModel(language: String): Boolean = when (modelKeyFor(language)) {
        "" -> false
        "en" -> englishFiles.complete
        else -> indicConformerFiles(language).complete
    }

    private fun getRecognizer(language: String, withHints: Boolean): OfflineRecognizer? {
        val modelKey = modelKeyFor(language) + if (withHints) HINTS else ""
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
        hintsLoaded = false

        // Read from the app's private files folder by absolute path. The engine ends the whole app when a file is missing, so look first.
        val modelConfig = run {
            val files = if (language == "en") englishFiles else indicConformerFiles(language)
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
        if (withHints) recognizer = withNameHints(modelConfig)
        hintsLoaded = recognizer != null
        if (withHints) onHints(hintsLoaded, SystemClock.elapsedRealtime() - loadStartMs)
        recognizer = recognizer ?: OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(modelConfig = modelConfig)
        )
        Log.d(PERF_TAG, "model load key=$modelKey deltaMs=${SystemClock.elapsedRealtime() - loadStartMs}")

        // Without its hints it is the ordinary one, and need not be loaded again as that.
        currentModelKey = if (hintsLoaded) modelKey else modelKey.removeSuffix(HINTS)

        return recognizer!!
    }

    /** The same model, looking at several readings at once so that a name can win. Null when that does not work here. */
    private fun withNameHints(plain: OfflineModelConfig): OfflineRecognizer? = try {
        val pieces = File(context.filesDir, "name-hints/pieces.txt")
        val wanted = NameHints.pieces(englishFiles.tokens.readLines())
        if (!pieces.isFile || pieces.readText() != wanted) {
            pieces.parentFile?.mkdirs()
            pieces.writeText(wanted)
        }
        hintsProven = false
        hintGuard.begin()
        OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                modelConfig = plain.copy(modelingUnit = "bpe", bpeVocab = pieces.absolutePath),
                decodingMethod = "modified_beam_search",
                hotwordsScore = NameHints.SCORE,
            )
        )
    } catch (e: Exception) {
        Log.w(PERF_TAG, "name hints do not work here: ${e.javaClass.simpleName}")
        hintGuard.failed()
        null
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
        val contacts = if (language == "en" && hintGuard.mayTry()) runCatching { names() }.getOrNull() else null
        val currentRecognizer = getRecognizer(language, withHints = contacts != null) ?: return ""
        val loadMs = SystemClock.elapsedRealtime() - getStartMs
        val stream = if (contacts != null && hintsLoaded) {
            runCatching { currentRecognizer.createStream(NameHints.line(contacts)) }.getOrElse { currentRecognizer.createStream() }
        } else {
            currentRecognizer.createStream()
        }

        try {
            val decodeStartMs = SystemClock.elapsedRealtime()
            stream.acceptWaveform(
                samples,
                sampleRate = sampleRate
            )

            currentRecognizer.decode(stream)

            val text = currentRecognizer.getResult(stream).text
            if (hintsLoaded && !hintsProven) {
                hintsProven = true
                hintGuard.worked()
            }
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
        private const val HINTS = "+names"

        // PERF-INSTRUMENTATION (temporary): remove with the perf-measurement pass.
        private const val PERF_TAG = "ITANTRA_PERF_STT"

        // Where the IndicConformer files are unpacked to (docs/SPEECH_FILES.md).
        const val INDIC_CONFORMER_DIR_NAME = "indicconformer"

    }
}
