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

    private var currentModelKey = ""
    private var recognizer: OfflineRecognizer? = null

    /** The names in the user's contacts, asked anew for every recording. Null: hints are switched off. */
    @Volatile var names: () -> List<String>? = { null }
    /** Tells how hints went when the model was loaded with them: whether they work, and how long loading took. Never a name. */
    @Volatile var onHints: (ok: Boolean, tookMs: Long) -> Unit = { _, _ -> }
    /** Tells when the Indian model gave no text: whether it was heard again, and whether that gave some. Never the text. */
    @Volatile var onSecondTry: (language: String, tried: Boolean, success: Boolean, tookMs: Long, audioMs: Long) -> Unit = { _, _, _, _, _ -> }
    private val hintGuard = HintGuard(File(context.filesDir, "name-hints/trying"), WeightsInApp.versionOf(context))
    private val inApp = WeightsInApp(context)
    private var fromApp = false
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

    /**
     * What one language needs: a vocabulary, the weights it shares with others, and the parts of one of the two decoders.
     * Weights that are not on the phone as a file of their own may be inside the app, as [folder].
     */
    private inner class ModelFiles(val tokens: File, val weights: File?, val parts: List<File>, val transducer: Boolean, val pieces: File? = null, val folder: String? = null, val old: Boolean = false) {
        val weightsInApp get() = folder != null && weights?.isFile == false && inApp.has(folder)
        val missing get() = (parts + tokens + listOfNotNull(weights.takeUnless { weightsInApp })).filterNot { it.isFile }
        val complete get() = missing.isEmpty()
    }

    /**
     * RNN-T where it was measured to be better than CTC on the same recordings, which is every language but Kannada.
     * The encoder is in 4 bits. After an update the files of version 1.3 go on working until the new ones are there.
     */
    private fun indicConformerFiles(language: String): ModelFiles {
        val new = indicConformerFiles(language, File(context.filesDir, "indicconformer-600m"), "4bit.bin", old = false)
        if (new.complete) return new
        return indicConformerFiles(language, File(context.filesDir, "indicconformer"), "shared/encoder.weights.bin", old = true).takeIf { it.complete } ?: new
    }

    private fun indicConformerFiles(language: String, dir: File, weights: String, old: Boolean): ModelFiles {
        val ctc = language in ctcLanguages
        val parts = if (ctc) listOf("$language.onnx") else listOf("rnnt-encoder.onnx", "rnnt-decoder.int8.onnx", "$language-joiner.int8.onnx")
        return ModelFiles(
            File(dir, "languages/$language/tokens.txt"), File(dir, weights), parts.map { File(dir, it) },
            transducer = !ctc, folder = dir.name.takeUnless { old }, old = old,
        )
    }

    /** Parakeet, 600 million parameters, its encoder in 4 bits. It gets more Indian names right than the one with 110 million. */
    private val newEnglish = File(context.filesDir, "parakeet-en-600m").let { dir ->
        ModelFiles(
            File(dir, "tokens.txt"), File(dir, "4bit.bin"), listOf("encoder.onnx", "decoder.int8.onnx", "joiner.int8.onnx").map { File(dir, it) },
            transducer = true, pieces = File(dir, "bpe.vocab"), folder = dir.name,
        )
    }

    /** The one of version 1.3, 110 million parameters. After an update it goes on working until the new one is there. */
    private val oldEnglish = File(context.filesDir, "parakeet-en").let { dir ->
        ModelFiles(File(dir, "tokens.txt"), null, listOf("encoder", "decoder", "joiner").map { File(dir, "$it.int8.onnx") }, transducer = true, old = true)
    }

    private fun englishFiles() = if (!newEnglish.complete && oldEnglish.complete) oldEnglish else newEnglish

    /**
     * True when the files for [language] are on the phone. An IndicConformer language is false until
     * its files are unpacked. Lets the app tell "no model" apart from "heard nothing".
     */
    fun hasModel(language: String): Boolean = when (modelKeyFor(language)) {
        "" -> false
        "en" -> englishFiles().complete
        else -> indicConformerFiles(language).complete
    }

    private fun filesFor(language: String) = if (language == "en") englishFiles() else indicConformerFiles(language)

    private fun getRecognizer(language: String, withHints: Boolean): OfflineRecognizer? = synchronized(LOADING) { loaded(language, withHints) }

    private fun loaded(language: String, withHints: Boolean): OfflineRecognizer? {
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
        val files = filesFor(language)
        val modelConfig = run {
            val missing = files.missing
            if (missing.isNotEmpty()) {
                Log.e(PERF_TAG, "speech files missing for language=$language: $missing")
                return null
            }
            val place = if (files.weightsInApp) inApp.place(files.folder!!, files.parts[0]) ?: return unpackInstead(language, withHints) else null
            fromApp = place != null
            val paths = files.parts.map { it.absolutePath }.toMutableList()
            if (place != null) paths[0] = place.graph
            val provider = place?.provider ?: "cpu"
            if (files.transducer) OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = paths[0], decoder = paths[1], joiner = paths[2]),
                tokens = files.tokens.absolutePath,
                modelType = "nemo_transducer",
                numThreads = 2,
                provider = provider
            ) else OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = paths[0]),
                tokens = files.tokens.absolutePath,
                numThreads = 2,
                provider = provider
            )
        }

        // PERF-INSTRUMENTATION (temporary): model construction cost, first load vs reuse.
        val loadStartMs = SystemClock.elapsedRealtime()
        if (withHints) recognizer = withNameHints(modelConfig, files)
        hintsLoaded = recognizer != null
        if (withHints) onHints(hintsLoaded, SystemClock.elapsedRealtime() - loadStartMs)
        recognizer = recognizer ?: try {
            OfflineRecognizer(assetManager = null, config = OfflineRecognizerConfig(modelConfig = modelConfig))
        } catch (e: Exception) {
            if (!fromApp) throw e
            // Then it was not the fault of the hints either.
            hintGuard.forget()
            return unpackInstead(language, withHints)
        }
        Log.d(PERF_TAG, "model load key=$modelKey deltaMs=${SystemClock.elapsedRealtime() - loadStartMs}")

        // Without its hints it is the ordinary one, and need not be loaded again as that.
        currentModelKey = if (hintsLoaded) modelKey else modelKey.removeSuffix(HINTS)

        return recognizer!!
    }

    /** The weights cannot be read inside the app on this phone. They are unpacked from now on; an older model may help out meanwhile. */
    private fun unpackInstead(language: String, withHints: Boolean): OfflineRecognizer? {
        inApp.failed()
        SpeechSetup.start(context, again = true)
        val files = filesFor(language)
        return if (files.complete) loaded(language, withHints) else null
    }

    /**
     * Whether speech really works with the files of this version: both models are loaded, one after the other, and hear a second of
     * hiss. Only then may the files of an older version go.
     */
    fun provesItself(): Boolean = try {
        val hiss = java.util.Random(1).let { r -> FloatArray(16_000) { (r.nextFloat() - 0.5f) / 50 } }
        listOf("en", "hi").all { language ->
            hasModel(language) && !filesFor(language).old && getRecognizer(language, withHints = false) != null && run { recognizeAudio(hiss, 16_000, language); !filesFor(language).old }
        }
    } catch (e: Exception) {
        Log.w(PERF_TAG, "speech did not prove itself: ${e.javaClass.simpleName}")
        false
    } finally {
        release()
    }

    /** The same model, looking at several readings at once so that a name can win. Null when that does not work here. */
    private fun withNameHints(plain: OfflineModelConfig, files: ModelFiles): OfflineRecognizer? = try {
        // The engine ends the whole app when this file is missing, so look first.
        files.pieces?.let { if (!it.isFile) throw java.io.FileNotFoundException(it.name) }
        val pieces = files.pieces ?: File(context.filesDir, "name-hints/pieces.txt").also { made ->
            val wanted = NameHints.pieces(files.tokens.readLines())
            if (!made.isFile || made.readText() != wanted) {
                made.parentFile?.mkdirs()
                made.writeText(wanted)
            }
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
        val hints = if (contacts != null && hintsLoaded) NameHints.line(contacts) else null
        val decodeStartMs = SystemClock.elapsedRealtime()
        val second = SecondTry(language, sampleRate, SystemClock::elapsedRealtime)
        val text = LongSound.pieces(samples, sampleRate).map { piece ->
            second.hear(if (piece.count() == samples.size) samples else samples.copyOfRange(piece.first, piece.last + 1)) { hear(currentRecognizer, it, sampleRate, hints) }
        }.filter { it.isNotBlank() }.joinToString(" ") { it.trim() }
        if (second.silent) onSecondTry(language, second.tried, second.success, second.tookMs, audioMs)
        if (hintsLoaded && !hintsProven) {
            hintsProven = true
            hintGuard.worked()
        }
        if (fromApp) inApp.worked()
        val decodeMs = SystemClock.elapsedRealtime() - decodeStartMs
        Log.d(
            PERF_TAG,
            "decode lang=$language audioMs=$audioMs loadMs=$loadMs decodeMs=$decodeMs " +
                "rtf=${if (audioMs > 0) decodeMs.toDouble() / audioMs else -1.0} textLen=${text.length}"
        )
        return text
    }

    private fun hear(recognizer: OfflineRecognizer, samples: FloatArray, sampleRate: Int, hints: String?): String {
        val stream = hints?.let { runCatching { recognizer.createStream(it) }.getOrNull() } ?: recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate = sampleRate)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text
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

        /** Held while a model is loaded. Old files are deleted only outside of that. */
        internal val LOADING = Any()

        // PERF-INSTRUMENTATION (temporary): remove with the perf-measurement pass.
        private const val PERF_TAG = "ITANTRA_PERF_STT"
    }
}
