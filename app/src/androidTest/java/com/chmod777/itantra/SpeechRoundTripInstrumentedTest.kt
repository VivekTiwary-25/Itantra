package com.chmod777.itantra

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import speech.SpeechEngine
import speech.SpeechFiles
import speech.SpeechSetup

/**
 * Every language on the real phone, without a sound: the voice says a sentence, and the speech recognition of the
 * same app writes down what it hears. Needs a build that contains the speech files. Times are logged under ITANTRA_ROUND.
 */
@RunWith(AndroidJUnit4::class)
class SpeechRoundTripInstrumentedTest {
    private val sentences = mapOf(
        "hi" to "आश्रय स्थल पर मिलिए, पानी बढ़ रहा है।",
        "bn" to "আশ্রয়কেন্দ্রে আসুন, জল বাড়ছে।",
        "gu" to "આશ્રય સ્થળ પર મળો, પાણી વધી રહ્યું છે.",
        "kn" to "ಆಶ್ರಯ ತಾಣಕ್ಕೆ ಬನ್ನಿ, ನೀರು ಏರುತ್ತಿದೆ.",
        "ml" to "അഭയകേന്ദ്രത്തിലേക്ക് വരൂ, വെള്ളം ഉയരുന്നു.",
        "mr" to "आश्रयस्थानावर भेटा, पाणी वाढत आहे.",
        "or" to "ଆଶ୍ରୟସ୍ଥଳକୁ ଆସନ୍ତୁ, ପାଣି ବଢ଼ୁଛି।",
        "ta" to "தங்குமிடத்திற்கு வாருங்கள், தண்ணீர் உயர்கிறது.",
        "te" to "ఆశ్రయానికి రండి, నీరు పెరుగుతోంది.",
        "en" to "Meet me at the shelter, the water is rising.",
    )

    @Test fun everyVoiceIsUnderstood() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SpeechSetup.start(context)
        val until = SystemClock.elapsedRealtime() + 180_000
        while (SpeechSetup.state.value.let { it is SpeechFiles.State.Waiting || it is SpeechFiles.State.Copying } && SystemClock.elapsedRealtime() < until) Thread.sleep(500)
        assumeTrue("this build has no speech files", SpeechSetup.state.value == SpeechFiles.State.Ready)
        val engine = SpeechEngine(context)
        val bad = ArrayList<String>()
        for ((language, text) in sentences) {
            assertTrue("no voice for $language", engine.canSpeak(language))
            assertTrue("no recognition for $language", engine.canTranscribe(language))
            val t0 = SystemClock.elapsedRealtime()
            engine.prepareVoice(language)
            val t1 = SystemClock.elapsedRealtime()
            val (sound, rate) = engine.ttsHelper.render(text, language)
            val t2 = SystemClock.elapsedRealtime()
            val heard = engine.recognize(sound, rate, language)
            val t3 = SystemClock.elapsedRealtime()
            engine.recognize(sound, rate, language)
            val t4 = SystemClock.elapsedRealtime()
            val errors = errors(letters(text), letters(heard))
            Log.i("ITANTRA_ROUND", "$language wrong=$errors% sound=${sound.size * 1000L / rate}ms voiceLoad=${t1 - t0} speak=${t2 - t1} firstHear=${t3 - t2} hear=${t4 - t3} pssMb=${Debug.getPss() / 1024} heard=$heard")
            if (errors > 30) bad += "$language $errors%: $heard"
        }
        engine.release()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    private fun letters(s: String) = s.lowercase().filter { it.isLetter() || Character.getType(it).let { t -> t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt() } }

    /** Letters to change, add or remove, in percent of the right text. */
    private fun errors(right: String, heard: String): Int {
        var row = IntArray(heard.length + 1) { it }
        for (i in right.indices) {
            val next = IntArray(heard.length + 1)
            next[0] = i + 1
            for (j in heard.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (right[i] == heard[j]) 0 else 1)
            row = next
        }
        return row.last() * 100 / right.length
    }
}
