package com.chmod777.itantra

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import speech.SpeechEngine
import speech.SpeechFiles
import speech.SpeechSetup
import java.io.File

/**
 * Name hints with the real model, without a sound: the English voice says sentences with names, and the speech
 * recognition hears them with and without hints. Needs a build that contains the speech files. Times and memory
 * are logged under ITANTRA_HINTS. The names here are made up.
 */
@RunWith(AndroidJUnit4::class)
class NameHintsInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.filesDir, "name-hints")
    private val names = listOf("Harish", "Meenakshi", "Lakshmi", "Venkatesh")
    private val sentences = listOf(
        "Harish is at the shelter in Nagpur.",
        "Tell Meenakshi the water is rising.",
        "Lakshmi and Venkatesh are coming from Madurai.",
        "Help is on the way.",
    )

    @Before fun files() {
        SpeechSetup.start(context)
        val until = SystemClock.elapsedRealtime() + 180_000
        while (SpeechSetup.state.value.let { it is SpeechFiles.State.Waiting || it is SpeechFiles.State.Copying } && SystemClock.elapsedRealtime() < until) Thread.sleep(500)
        assumeTrue("this build has no speech files", SpeechSetup.state.value == SpeechFiles.State.Ready)
    }

    private fun sounds(): Pair<List<FloatArray>, Int> {
        val voice = SpeechEngine(context)
        var rate = 0
        val sounds = sentences.map { text -> voice.ttsHelper.render(text, "en").let { (sound, r) -> rate = r; sound } }
        voice.release()
        return sounds to rate
    }

    /** Hears everything twice and gives back what the second time brought, with its time. */
    private fun hear(engine: SpeechEngine, how: String, sounds: List<FloatArray>, rate: Int): List<String> {
        val t0 = SystemClock.elapsedRealtime()
        sounds.forEach { engine.recognize(it, rate, "en") }
        val t1 = SystemClock.elapsedRealtime()
        val heard = sounds.map { engine.recognize(it, rate, "en") }
        val t2 = SystemClock.elapsedRealtime()
        Log.i("ITANTRA_HINTS", "$how first=${t1 - t0}ms again=${t2 - t1}ms sound=${sounds.sumOf { it.size } * 1000L / rate}ms pssMb=${Debug.getPss() / 1024} heard=$heard")
        return heard
    }

    @Test fun hintsWorkAndNothingIsInvented() {
        folder.deleteRecursively()
        val (sounds, rate) = sounds()
        val plain = SpeechEngine(context)
        hear(plain, "without", sounds, rate)
        plain.release()
        var loaded: Boolean? = null
        val engine = SpeechEngine(context)
        engine.expectNames({ names }) { ok, tookMs -> loaded = ok; Log.i("ITANTRA_HINTS", "loaded=$ok took=${tookMs}ms") }
        val heard = hear(engine, "with", sounds, rate)
        assertEquals("the hints were loaded", true, loaded)
        assertTrue("a sentence without a name got none: ${heard[3]}", names.none { heard[3].contains(it, ignoreCase = true) })
        engine.release()
    }

    @Test fun whenHintsCannotBeLoadedSpeechWorksAsBefore() {
        val (sounds, rate) = sounds()
        val plain = SpeechEngine(context)
        val right = plain.recognize(sounds[3], rate, "en")
        plain.release()
        folder.deleteRecursively()
        val pieces = File(context.filesDir, "parakeet-en-600m/bpe.vocab")
        val away = File(context.filesDir, "bpe.away")
        assertTrue(pieces.renameTo(away))
        try {
            var loaded: Boolean? = null
            val engine = SpeechEngine(context)
            engine.expectNames({ names }) { ok, _ -> loaded = ok }
            assertEquals(right, engine.recognize(sounds[3], rate, "en"))
            assertEquals(false, loaded)
            engine.release()
        } finally {
            away.renameTo(pieces)
            folder.deleteRecursively()
        }
    }
}
