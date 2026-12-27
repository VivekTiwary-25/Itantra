package com.chmod777.itantra

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.chmod777.itantra.speechtext.LatinLexicon
import com.chmod777.itantra.speechtext.Loudness
import com.chmod777.itantra.speechtext.SpeechTextCleaner
import com.chmod777.itantra.speechtext.SpokenText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Reads text aloud, without internet, with the Indic Tiny TTS voices on sherpa-onnx.
 *
 * [speak] blocks until everything is said, so every caller must already be off the main thread.
 * Calls are serialised because they share one AudioTrack and the native engines.
 */
class TtsHelper(private val context: Context) {

    private class Voice(val engine: OfflineTts, val cleaner: SpeechTextCleaner)

    /** The languages whose voice is in this build. The engine ends the whole app when a file is missing, so it is never asked to try. */
    private val languages: Set<String> by lazy {
        val assets = context.assets
        if ("vocos.onnx" !in assets.list(FOLDER).orEmpty()) emptySet()
        else LANGUAGES.filter { assets.list("$FOLDER/$it").orEmpty().toSet().containsAll(listOf("model.onnx", "tokens.txt")) }.toSet()
    }

    private val lock = Any()
    /** Longest unused first. */
    private val voices = LinkedHashMap<String, Voice>(4, 0.75f, true)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voice").apply { isDaemon = true } }

    fun isSupported(languageCode: String): Boolean = languageCode in languages

    /** Counts every request to stop, so that one that comes while a voice is still loading is not missed. */
    @Volatile private var stops = 0

    /** True only while a voice can really be heard, not while it is being prepared. */
    @Volatile var audible = false
        private set
    @Volatile var lastAudibleMs = -1_000_000L
        private set

    /** Ends whatever is being spoken, or about to be, within a few milliseconds. Never blocks. */
    fun stopSpeaking() { stops++ }

    /** Loads the voice now, so that the first sentence does not wait for it. Blocks. */
    fun prepare(languageCode: String) {
        if (!isSupported(languageCode)) return
        synchronized(lock) {
            runCatching { voice(languageCode) }.onFailure { Log.e(TAG, "model init failed for '$languageCode'", it) }
        }
    }

    fun speak(text: String, languageCode: String) {
        val stopsBefore = stops
        // Never log the message itself; its length is enough to follow what happens.
        Log.d(TAG, "speak lang=$languageCode textLen=${text.length}")
        if (!isSupported(languageCode)) {
            Log.w(TAG, "no voice for '$languageCode'; text is delivered but not spoken")
            return
        }
        synchronized(lock) {
            val stopped = { stops != stopsBefore }
            if (stopped()) return
            try {
                val voice = voice(languageCode)
                val spoken = voice.cleaner.clean(text)
                if (spoken.unspoken.isNotEmpty()) Log.w(TAG, "no sound for ${spoken.unspoken.size} words lang=$languageCode")
                if (spoken.chunks.isNotEmpty() && !stopped()) say(voice.engine, spoken, stopped)
            } catch (e: Throwable) {
                Log.e(TAG, "synthesis/playback failed for '$languageCode'", e)
            }
        }
    }

    /** What would be heard, without making a sound, and its sample rate. For checking the voices on a phone. */
    internal fun render(text: String, languageCode: String): Pair<FloatArray, Int> = synchronized(lock) {
        val voice = voice(languageCode)
        val spoken = voice.cleaner.clean(text)
        val parts = spoken.chunks.indices.map { synthesise(voice.engine, spoken, it) }
        parts.fold(FloatArray(0)) { all, part -> all + part } to voice.engine.sampleRate()
    }

    /** Releases native engines and any audio resources. Safe to call repeatedly. */
    fun release() {
        synchronized(lock) {
            voices.values.forEach { it.engine.release() }
            voices.clear()
        }
    }

    // ---- Internal implementation below ----

    private fun voice(language: String): Voice {
        voices[language]?.let { return it }
        // One loaded voice takes up to 200 MB. Two are enough for a talk between two languages.
        while (voices.size >= KEEP_LOADED) {
            val oldest = voices.keys.first()
            voices.remove(oldest)?.engine?.release()
        }
        val startMs = SystemClock.elapsedRealtime()
        val assets = context.assets
        val folder = "$FOLDER/$language"
        val engine = OfflineTts(
            assetManager = assets,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    matcha = OfflineTtsMatchaModelConfig(
                        acousticModel = "$folder/model.onnx",
                        vocoder = "$FOLDER/vocos.onnx",
                        tokens = "$folder/tokens.txt",
                        noiseScale = 0.667f,
                        lengthScale = 1.0f,
                    ),
                    numThreads = 2,
                    debug = false,
                ),
                silenceScale = 1.0f,
            ),
        )
        val letters = assets.open("$folder/tokens.txt").bufferedReader().useLines { SpeechTextCleaner.vocabularyOf(it) }
        val latin = if ("$language.tsv" in assets.list("latin").orEmpty()) assets.open("latin/$language.tsv").bufferedReader().useLines { LatinLexicon.parse(it) } else LatinLexicon.EMPTY
        Log.d(TAG, "voice ready lang=$language deltaMs=${SystemClock.elapsedRealtime() - startMs}")
        return Voice(engine, SpeechTextCleaner(language, letters, latin)).also { voices[language] = it }
    }

    private fun synthesise(engine: OfflineTts, text: SpokenText, chunk: Int): FloatArray {
        val startMs = SystemClock.elapsedRealtime()
        val audio = engine.generateWithConfig(
            "",
            GenerationConfig(
                sid = 0, speed = 1.0f, silenceScale = 1.0f,
                tokens = text.tokens(chunk),
                // Otherwise the library cuts at every comma.
                extra = mapOf("min_words_in_sentence" to "100000"),
            ),
        )
        Log.d(TAG, "synthesis done chunk=$chunk samples=${audio.samples.size} rate=${audio.sampleRate} deltaMs=${SystemClock.elapsedRealtime() - startMs}")
        return Loudness.raise(audio.samples)
    }

    /** Each sentence is prepared while the one before it is being heard. */
    private fun say(engine: OfflineTts, text: SpokenText, stopped: () -> Boolean) {
        val rate = engine.sampleRate()
        fun prepare(i: Int) = worker.submit(Callable { if (stopped()) FloatArray(0) else synthesise(engine, text, i) })
        var next = prepare(0)
        var track: AudioTrack? = null
        var written = 0
        try {
            for (i in text.chunks.indices) {
                val samples = next.get()
                if (i < text.chunks.lastIndex) next = prepare(i + 1)
                if (stopped()) break
                val playing = track ?: open(rate).also {
                    track = it
                    Log.d(TAG, "playback start rate=$rate")
                    audible = true
                    it.play()
                }
                val heard = write(playing, samples, rate, stopped)
                written += heard
                if (heard < samples.size && !stopped()) {
                    // The output broke off, for example when headphones came or went. The rest is said on a new one.
                    Log.w(TAG, "playback broke off, starting again")
                    close(playing)
                    val rest = samples.copyOfRange(heard, samples.size)
                    written = open(rate).also { track = it; it.play() }.let { write(it, rest, rate, stopped) }
                }
                if (i < text.chunks.lastIndex) written += write(track ?: playing, FloatArray(rate * PAUSE_MS / 1000), rate, stopped)
            }
            track?.let { if (!stopped()) awaitDrain(it, written, rate) }
            Log.d(TAG, "playback end samples=$written stopped=${stopped()}")
        } finally {
            track?.let {
                close(it)
                lastAudibleMs = SystemClock.elapsedRealtime()
                audible = false
            }
            // The engine may only be freed when nobody uses it any more.
            runCatching { next.get() }
        }
    }

    private fun open(sampleRate: Int): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBufferSize, 3 * (sampleRate / 10) * BYTES_PER_FLOAT))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** In short pieces, so that a stop is heard at once. */
    private fun write(track: AudioTrack, samples: FloatArray, sampleRate: Int, stopped: () -> Boolean): Int {
        var written = 0
        while (written < samples.size && !stopped()) {
            val n = track.write(samples, written, minOf(sampleRate / 10, samples.size - written), AudioTrack.WRITE_BLOCKING)
            if (n <= 0) break
            written += n
        }
        return written
    }

    /**
     * A blocking write only guarantees the samples were queued, so wait for the
     * playback head to reach them before tearing the track down. The timeout keeps
     * a stalled audio device from pinning this thread.
     */
    private fun awaitDrain(track: AudioTrack, totalFrames: Int, sampleRate: Int) {
        val left = totalFrames - track.playbackHeadPosition
        val deadline = SystemClock.elapsedRealtime() + left * 1000L / sampleRate + DRAIN_GRACE_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (track.playbackHeadPosition >= totalFrames) return
            Thread.sleep(DRAIN_POLL_MS)
        }
        Log.w(TAG, "playback did not drain in time")
    }

    private fun close(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
            track.stop()
        }
        runCatching { track.release() }
    }

    private companion object {
        const val TAG = "ITANTRA_TTS"
        const val FOLDER = "voices"
        val LANGUAGES = listOf("hi", "bn", "gu", "kn", "ml", "mr", "or", "ta", "te", "en")
        const val KEEP_LOADED = 2
        const val PAUSE_MS = 150
        const val BYTES_PER_FLOAT = 4
        const val DRAIN_GRACE_MS = 750L
        const val DRAIN_POLL_MS = 20L
    }
}
