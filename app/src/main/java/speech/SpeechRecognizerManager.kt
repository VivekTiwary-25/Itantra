package speech

import android.app.ActivityManager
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
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SpeechRecognizerManager(private val context: Context) {

    // Languages served by IndicConformer. English has a model of its own.
    private val indicConformerLanguages = setOf("hi", "gu", "mr", "ta", "te", "or", "bn", "kn", "ml")

    private val ctcLanguages = setOf("kn")

    /** One model in memory. [fromApp]: its big weights are read inside the installed app. [early]: loaded before anybody spoke. */
    private class Loaded(val key: String, val language: String, val recognizer: OfflineRecognizer, val cores: Int, val fromApp: Boolean, val hints: Boolean, val early: Boolean) {
        var trying = false
        var hintsProven = false
    }

    /** Languages to load early, the chosen one first, and none when it is not the time for it. Null: this manager never loads early. */
    @Volatile var languages: (() -> List<String>)? = null
    /** Somebody is speaking, although no sentence has arrived yet. */
    @Volatile var speaking: () -> Boolean = { false }
    /** The app is in the background. */
    @Volatile var away: () -> Boolean = { false }
    @Volatile var onLoaded: (kind: String, language: String, tookMs: Long, cores: Int, models: Int, by: String) -> Unit = { _, _, _, _, _, _ -> }
    @Volatile var onWritten: (language: String, audioMs: Long, tookMs: Long, cores: Int, models: Int) -> Unit = { _, _, _, _, _ -> }
    @Volatile var onMemory: (state: String, freeMb: Long, early: Boolean, why: String, peakMb: Long?) -> Unit = { _, _, _, _, _ -> }

    private val memory = object : ModelShelf.Memory {
        override fun against(key: String, freed: List<String>, second: Boolean) = SpeechMemory.against(key, freed, second, phone())
        override fun hopeless(key: String, freed: List<String>) = SpeechMemory.hopeless(key, freed, phone())
    }
    private val shelf: ModelShelf<Loaded> = ModelShelf(
        load = { key, cores -> load(key, cores) },
        free = { it.recognizer.release() },
        keyOf = { it.key },
        now = SystemClock::elapsedRealtime,
        memory = memory,
        onLoaded = { model, tookMs, ahead -> loadedNow(model, tookMs, ahead) },
        tell = { state, early, why -> onMemory(state, phone().freeMb, early, why, peakMb()) },
    )
    val oneKept get() = shelf.oneKept

    // Not a low priority: the engine's own threads are started from here, and would stay that slow for good.
    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { Thread(it, "speech ahead").apply { isDaemon = true } } }
    private val asked = AtomicBoolean()
    /** True on the thread that loads a model early. */
    private val loadsEarly = ThreadLocal<Boolean>()
    /** The next look at a model that nobody uses. Only touched by [worker]. */
    private var nextLook: ScheduledFuture<*>? = null

    /** The names in the user's contacts, asked anew for every recording. Null: hints are switched off. */
    @Volatile var names: () -> List<String>? = { null }
    /** Tells how hints went when the model was loaded with them: whether they work, and how long loading took. Never a name. */
    @Volatile var onHints: (ok: Boolean, tookMs: Long) -> Unit = { _, _ -> }
    /** Tells when the Indian model gave no text: whether it was heard again, and whether that gave some. Never the text. */
    @Volatile var onSecondTry: (language: String, tried: Boolean, success: Boolean, tookMs: Long, audioMs: Long) -> Unit = { _, _, _, _, _ -> }
    private val hintGuard = HintGuard(File(context.filesDir, "name-hints/trying"), WeightsInApp.versionOf(context))
    private val inApp = WeightsInApp(context)
    /** Nothing is loaded early any more after the engine has ended the app twice while doing that. Speaking still tries. */
    private val earlyGuard = HintGuard(File(context.filesDir, "speech-ahead/trying"), WeightsInApp.versionOf(context))

    /** The switch was used. Whatever went wrong before is tried again. */
    fun forgetHintTrouble() = hintGuard.forget()
    fun forgetEarlyTrouble() = earlyGuard.forget()

    private fun phone(): SpeechMemory.Phone {
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return SpeechMemory.Phone(info.availMem shr 20, info.threshold shr 20, info.lowMemory, manager.isLowRamDevice)
    }

    private fun peakMb(): Long? = runCatching { SpeechMemory.peakMb(File("/proc/self/status").readLines()) }.getOrNull()

    /** See [ModelShelf.early] and [ModelShelf.fast]. */
    fun setSpeed(early: Boolean, fast: Boolean) {
        shelf.early = early
        shelf.fast = fast
        prepare()
        lookIn(0)
    }

    /** Loads early what [languages] asks for, in the background. Safe to call often. */
    fun prepare() {
        val wanted = languages ?: return
        if (!asked.compareAndSet(false, true)) return
        worker.execute {
            asked.set(false)
            val may = earlyGuard.mayTry() && runCatching { wanted().isNotEmpty() }.getOrDefault(false)
            if (may) earlyGuard.begin()
            loadsEarly.set(true)
            runCatching { shelf.ahead { if (!may) emptyList() else wanted().filter(::hasModel).map { modelKeyFor(it) + if (namesFor(it) != null) HINTS else "" } } }
                .onFailure { Log.w(PERF_TAG, "early loading failed: ${it.javaClass.simpleName}") }
            if (may) earlyGuard.worked()
        }
    }

    /** Android asks for memory. Never waits. */
    fun memoryIsLow(what: SpeechMemory.LetGo) {
        if (languages == null || what == SpeechMemory.LetGo.NOTHING) return
        val low = what == SpeechMemory.LetGo.ALL
        if (low) shelf.memoryIsLow()
        worker.execute { runCatching { shelf.letGo(onlyUnused = !low || speaking()) } }
        if (low) worker.schedule(Runnable { prepare() }, ModelShelf.CALM_MS + 1_000, TimeUnit.MILLISECONDS)
    }

    private fun lookIn(ms: Long) {
        if (languages == null) return
        worker.execute {
            nextLook?.cancel(false)
            nextLook = worker.schedule(Runnable { runCatching { look() } }, ms, TimeUnit.MILLISECONDS)
        }
    }

    /** Once a minute while a model is loaded, because newer Android versions hardly say any more that memory is low. */
    private fun look() {
        if (shelf.count == 0) return
        if (phone().low) memoryIsLow(SpeechMemory.LetGo.ALL)
        // In the background a big app is the first that Android ends, and with it goes the SOS.
        lookIn(shelf.letGoIdle(away() && !speaking()) ?: ModelShelf.IDLE_MS)
    }

    private fun loadedNow(model: Loaded, tookMs: Long, ahead: Boolean) {
        onLoaded(ModelShelf.family(model.key), model.language, tookMs, model.cores, shelf.count, if (ahead) "ahead" else "sentence")
        lookIn(ModelShelf.IDLE_MS)
    }

    /**
     * Notes of the guards for a model that was loaded early are written only now that it hears for the first time. Until then
     * [earlyGuard] watches alone: an app that is closed while it loads, or before anybody speaks, says nothing about hints or weights.
     */
    private fun tries(model: Loaded) {
        if (!model.early || model.trying) return
        model.trying = true
        if (model.hints) hintGuard.begin()
        if (model.fromApp) inApp.begin()
    }

    private fun worked(model: Loaded) {
        if (model.hints && !model.hintsProven) {
            model.hintsProven = true
            hintGuard.worked()
        }
        if (model.fromApp) inApp.worked()
    }

    /** Null: the model for [language] is loaded without hints. */
    private fun namesFor(language: String): List<String>? = if (language == "en" && hintGuard.mayTry()) runCatching { names() }.getOrNull() else null

    private fun hiss() = java.util.Random(1).let { r -> FloatArray(16_000) { (r.nextFloat() - 0.5f) / 50 } }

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

    private fun getRecognizer(language: String, withHints: Boolean): Loaded? {
        val modelKey = modelKeyFor(language)
        if (modelKey.isEmpty()) {
            Log.e(PERF_TAG, "no speech model for language=$language")
            return null
        }
        return shelf.take(modelKey + if (withHints) HINTS else "")
    }

    private fun load(key: String, cores: Int): Loaded? =
        synchronized(LOADING) { loaded(if (key.startsWith("ic-")) key.removePrefix("ic-") else "en", key.endsWith(HINTS), cores) }

    private fun loaded(language: String, withHints: Boolean, cores: Int): Loaded? {
        // Read from the app's private files folder by absolute path. The engine ends the whole app when a file is missing, so look first.
        val files = filesFor(language)
        val fromApp: Boolean
        val modelConfig = run {
            val missing = files.missing
            if (missing.isNotEmpty()) {
                Log.e(PERF_TAG, "speech files missing for language=$language: $missing")
                return null
            }
            val place = if (files.weightsInApp) inApp.place(files.folder!!, files.parts[0], note = loadsEarly.get() != true) ?: return unpackInstead(language, withHints, cores) else null
            fromApp = place != null
            val paths = files.parts.map { it.absolutePath }.toMutableList()
            if (place != null) paths[0] = place.graph
            val provider = place?.provider ?: "cpu"
            if (files.transducer) OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder = paths[0], decoder = paths[1], joiner = paths[2]),
                tokens = files.tokens.absolutePath,
                modelType = "nemo_transducer",
                numThreads = cores,
                provider = provider
            ) else OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = paths[0]),
                tokens = files.tokens.absolutePath,
                numThreads = cores,
                provider = provider
            )
        }

        // PERF-INSTRUMENTATION (temporary): model construction cost, first load vs reuse.
        val loadStartMs = SystemClock.elapsedRealtime()
        val hinted = if (withHints) withNameHints(modelConfig, files) else null
        if (withHints) onHints(hinted != null, SystemClock.elapsedRealtime() - loadStartMs)
        val recognizer = hinted ?: try {
            OfflineRecognizer(assetManager = null, config = OfflineRecognizerConfig(modelConfig = modelConfig))
        } catch (e: Exception) {
            // With too little memory it says nothing about the weights inside the app.
            // Then it was not the fault of the hints either.
            if (withHints) hintGuard.forget()
            if (!fromApp || phone().low) throw e
            return unpackInstead(language, withHints, cores)
        }
        // Without its hints it is the ordinary one, and need not be loaded again as that.
        val modelKey = modelKeyFor(language) + if (hinted != null) HINTS else ""
        Log.d(PERF_TAG, "model load key=$modelKey deltaMs=${SystemClock.elapsedRealtime() - loadStartMs}")
        return Loaded(modelKey, language, recognizer, cores, fromApp, hints = hinted != null, early = loadsEarly.get() == true)
    }

    /** The weights cannot be read inside the app on this phone. They are unpacked from now on; an older model may help out meanwhile. */
    private fun unpackInstead(language: String, withHints: Boolean, cores: Int): Loaded? {
        inApp.failed()
        SpeechSetup.start(context, again = true)
        val files = filesFor(language)
        return if (files.complete) loaded(language, withHints, cores) else null
    }

    /**
     * Whether speech really works with the files of this version: both models are loaded, one after the other, and hear a second of
     * hiss. Only then may the files of an older version go.
     */
    fun provesItself(): Boolean = try {
        listOf("en", "hi").all { language ->
            hasModel(language) && !filesFor(language).old && getRecognizer(language, withHints = false) != null && run { recognizeAudio(hiss(), 16_000, language); !filesFor(language).old }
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
        if (loadsEarly.get() != true) hintGuard.begin()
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
        if (phone().low) hintGuard.forget() else hintGuard.failed()
        null
    } catch (e: OutOfMemoryError) {
        hintGuard.forget() // not the fault of the hints
        throw e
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
        val contacts = namesFor(language)
        val model = getRecognizer(language, withHints = contacts != null) ?: return ""
        val currentRecognizer = model.recognizer
        val loadMs = SystemClock.elapsedRealtime() - getStartMs
        val hints = if (contacts != null && model.hints) NameHints.line(contacts) else null
        tries(model)
        val decodeStartMs = SystemClock.elapsedRealtime()
        val second = SecondTry(language, sampleRate, SystemClock::elapsedRealtime)
        val text = LongSound.pieces(samples, sampleRate).map { piece ->
            second.hear(if (piece.count() == samples.size) samples else samples.copyOfRange(piece.first, piece.last + 1)) { hear(currentRecognizer, it, sampleRate, hints) }
        }.filter { it.isNotBlank() }.joinToString(" ") { it.trim() }
        if (second.silent) onSecondTry(language, second.tried, second.success, second.tookMs, audioMs)
        worked(model)
        val decodeMs = SystemClock.elapsedRealtime() - decodeStartMs
        onWritten(language, audioMs, decodeMs, model.cores, shelf.count)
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

    /** One at a time. No model that [block] uses is freed before it returns. */
    fun <R> sentence(block: () -> R): R = shelf.sentence(block)

    fun release() = shelf.clear()

    companion object {
        private const val HINTS = "+names"

        /** Held while a model is loaded. Old files are deleted only outside of that. */
        internal val LOADING = Any()

        // PERF-INSTRUMENTATION (temporary): remove with the perf-measurement pass.
        private const val PERF_TAG = "ITANTRA_PERF_STT"
    }
}
