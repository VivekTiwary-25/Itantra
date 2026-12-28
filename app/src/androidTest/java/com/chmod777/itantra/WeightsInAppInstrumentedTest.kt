package com.chmod777.itantra

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * The big weights are read inside the installed app, and where that fails they are unpacked. Each test needs a process of
 * its own, so run them one by one (-e class ...#name). Needs a build with speech files. Logged under ITANTRA_IN_APP.
 */
@RunWith(AndroidJUnit4::class)
class WeightsInAppInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = context.filesDir
    private val sentence = "Meet me at the shelter, the water is rising."

    private fun waitReady() {
        val until = SystemClock.elapsedRealtime() + 300_000
        while (SpeechSetup.state.value.let { it is SpeechFiles.State.Waiting || it is SpeechFiles.State.Copying } && SystemClock.elapsedRealtime() < until) Thread.sleep(300)
    }

    @Before fun start() {
        SpeechSetup.start(context)
        waitReady()
        assumeTrue("this build has no speech files", SpeechSetup.state.value == SpeechFiles.State.Ready)
    }

    private fun unpacked() = files.walk().filter { it.isFile && it.name == "4bit.bin" }.map { it.path }.toList()
    private fun sound(): Pair<FloatArray, Int> = SpeechEngine(context).run { ttsHelper.render(sentence, "en").also { release() } }
    private fun words(s: String) = s.lowercase().filter { it.isLetter() || it == ' ' }

    @Test fun nothingBigIsUnpacked() {
        val (sound, rate) = sound()
        val engine = SpeechEngine(context)
        assertEquals(words(sentence), words(engine.recognize(sound, rate, "en")))
        for (language in listOf("hi", "kn")) { // the two kinds of decoder
            assertTrue(engine.canTranscribe(language))
            engine.recognize(sound, rate, language)
        }
        engine.release()
        Log.i("ITANTRA_IN_APP", "unpacked big files: ${unpacked()}")
        assertEquals(emptyList<String>(), unpacked())
        assertFalse("no note is left behind", File(files, "speech-in-app/trying").exists())
    }

    /** Where the pointed graph cannot be written, or the engine refuses it, the weights are unpacked and speech goes on. */
    @Test fun whenItFailsTheWeightsAreUnpacked() {
        val (sound, rate) = sound()
        val folder = File(files, "speech-in-app")
        folder.deleteRecursively()
        folder.writeText("a file where the folder should be")
        try {
            val engine = SpeechEngine(context)
            val first = engine.recognize(sound, rate, "en")
            Log.i("ITANTRA_IN_APP", "while it unpacks: '$first'")
            Thread.sleep(500)
            waitReady()
            assertEquals(SpeechFiles.State.Ready, SpeechSetup.state.value)
            assertEquals(words(sentence), words(engine.recognize(sound, rate, "en")))
            engine.release()
            assertTrue(unpacked().isNotEmpty())
        } finally {
            folder.delete()
        }
    }
}
