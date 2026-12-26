package com.chmod777.itantra.speechtext

import com.chmod777.itantra.speechtext.Voices.say
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpeechTextCleanerTest {
    @Test fun whatCannotBeSpokenIsReported() {
        val s = Voices.cleaner("hi").clean("ठीक है 😀 مرحبا")
        assertEquals(listOf("ठीक है"), s.chunks)
        assertEquals(listOf("😀", "مرحبا"), s.unspoken)
        assertEquals(listOf("नमस्ते"), Voices.cleaner("en").clean("hello नमस्ते").unspoken)
    }

    @Test fun otherIndianScriptsAreReadInTheVoicesScript() {
        for (language in Voices.languages - "en") {
            val s = Voices.cleaner(language).clean("नमस्ते বাংলা தமிழ் ಕನ್ನಡ മലയാളം ગુજરાતી ଓଡ଼ିଆ తెలుగు")
            assertEquals("$language ${s.unspoken}", emptyList<String>(), s.unspoken)
            assertEquals(language, 8, s.chunks.joinToString(" ").split(" ").size)
        }
    }

    @Test fun onlyKnownCharactersReachTheVoice() {
        val pool = "0123456789 .,:;-/₹$%@#&()+'\"\n।?!abcXYZअकिी्ংাকখ்தమిళಕೋമ്പୋଗુ😀—…٣०৫".toList()
        val random = Random(7)
        repeat(3000) {
            val text = String(CharArray(random.nextInt(1, 40)) { pool[random.nextInt(pool.size)] })
            for (language in Voices.languages) {
                val s = Voices.cleaner(language).clean(text)
                val known = Voices.vocabulary(language)
                assertTrue("$language <$text> -> ${s.chunks}", s.chunks.all { chunk -> chunk.isNotBlank() && chunk.length <= 250 && chunk.all { it in known && !it.isDigit() } })
                if (text.any { it.isDigit() }) assertTrue("$language <$text> lost its digits", s.chunks.isNotEmpty())
            }
        }
    }

    @Test fun nothingToSay() {
        for (language in Voices.languages) for (text in listOf("", "  ", "\n", "...", "?!")) assertTrue(Voices.cleaner(language).clean(text).chunks.isEmpty())
    }

    @Test fun longTextIsCutBetweenWords() {
        val word = "बचाव"
        val s = Voices.cleaner("hi").clean(List(200) { word }.joinToString(" "))
        assertTrue(s.chunks.size > 3)
        assertTrue(s.chunks.all { chunk -> chunk.length <= 250 && chunk.split(" ").all { it == word } })
        assertEquals(200, s.chunks.sumOf { it.split(" ").size })
    }

    @Test fun oneSentenceOneChunkAndTokensAreSingleCharacters() {
        val s = Voices.cleaner("hi").clean("आग लगी है। दूर रहिए।")
        assertEquals(listOf("आग लगी है।", "दूर रहिए।"), s.chunks)
        assertArrayEquals(arrayOf("आ", "ग", " ", "ल", "ग", "ी", " ", "ह", "ै", "।".takeIf { it[0] in Voices.vocabulary("hi") } ?: "."), s.tokens(0)[0])
    }

    @Test fun oldSpellingsOfOneLetterAgree() {
        assertEquals(say("ml", "അവൻ"), say("ml", "അവന\u0D4D\u200D"))
        assertEquals(say("hi", "ज़मीन"), say("hi", "\u095Bमीन"))
    }

    @Test fun webAddresses() {
        assertTrue(say("en", "see www.ndma.gov.in").endsWith("dot gov dot in"))
        assertTrue(say("en", "a@b.com").contains(" at "))
    }

    @Test(expected = IllegalArgumentException::class) fun unknownLanguage() {
        SpeechTextCleaner("xx", emptySet())
    }
}
