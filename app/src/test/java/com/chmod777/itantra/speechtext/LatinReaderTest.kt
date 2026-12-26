package com.chmod777.itantra.speechtext

import com.chmod777.itantra.speechtext.Voices.say
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LatinReaderTest {
    @Test fun knownWordsAndInitials() {
        assertEquals("हॉस्पिटल", say("hi", "hospital"))
        assertEquals("एस ओ एस", say("hi", "SOS"))
        assertEquals("जी पी एस", say("hi", "GPS"))
    }

    @Test fun capitalsForForceAreWords() {
        assertEquals(say("hi", "help water"), say("hi", "HELP WATER"))
    }

    @Test fun everyLatinWordIsHeardInEveryLanguage() {
        val typed = listOf("a", "Z", "xyz", "Rahul", "Zubeida", "strength", "queue", "HELP", "WhatsApp", "it's", "qwrtp", "ABCDEFG", "Itanagar", "Phulbani", "ok", "x", "jjjj")
        for (language in Voices.languages - "en") for (word in typed) {
            val spoken = Voices.cleaner(language).clean(word)
            assertTrue("$language $word", spoken.chunks.joinToString("").count { it.isLetter() } > 0)
            assertTrue("$language $word lost ${spoken.unspoken}", spoken.unspoken.isEmpty())
        }
    }

    @Test fun withoutAWordListRulesStillSpeak() {
        for (language in Voices.languages - "en") {
            val said = SpeechTextCleaner(language, Voices.vocabulary(language)).clean("Rahul hospital station")
            assertTrue(language, said.chunks.single().split(" ").size == 3 && said.unspoken.isEmpty())
        }
    }

    @Test fun wordsNextToNativeTextStayApart() {
        assertEquals("मुझे हॉस्पिटल जाना है", say("hi", "मुझे hospital जाना है"))
    }
}
