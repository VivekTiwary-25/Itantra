package com.chmod777.itantra.speechtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberWordsTest {
    private fun words(language: String) = IndianNumberWords(SpokenWordTables.all.getValue(language))

    @Test fun hindiUsesLakhAndCrore() {
        assertEquals("एक करोड़ पच्चीस लाख", words("hi").quantity("12500000"))
        assertEquals("एक हज़ार दो सौ पचास", words("hi").quantity("1250"))
    }

    @Test fun formsThatMeltTogether() {
        assertEquals("ஐயாயிரம்", words("ta").quantity("5000"))
        assertEquals("അയ്യായിരം", words("ml").quantity("5000"))
        assertEquals("వెయ్యి", words("te").quantity("1000"))
    }

    @Test fun leadingZeroAndVeryLongAreReadDigitByDigit() {
        assertEquals("शून्य शून्य सात", words("hi").quantity("007"))
        assertEquals(16, words("hi").quantity("1234567890123456").split(" ").size)
    }

    @Test fun everyNumberUpTo99AndEveryScaleHasWordsInEveryLanguage() {
        for ((language, w) in SpokenWordTables.all) {
            assertEquals(language, 100, w.units.size)
            assertEquals(language, 100, w.units.toSet().size)
            assertEquals(language, 26, w.letters.size)
            assertEquals(language, 12, w.months.size)
            val n = IndianNumberWords(w)
            for (x in listOf(100, 101, 999, 1000, 1001, 5000, 5005, 99_999, 100_000, 543_210, 10_000_000, 999_999_999)) {
                val said = n.quantity(x.toString())
                assertTrue("$language $x: $said", said.isNotBlank() && said.none { it.isDigit() })
            }
        }
    }

    @Test fun englishYears() {
        assertEquals("nineteen ninety eight", EnglishNumberWords.year("1998"))
        assertEquals("two thousand five", EnglishNumberWords.year("2005"))
        assertEquals("twenty twenty six", EnglishNumberWords.year("2026"))
        assertEquals("twenty first", EnglishNumberWords.ordinal(21))
    }
}
