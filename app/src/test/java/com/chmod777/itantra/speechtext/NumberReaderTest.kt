package com.chmod777.itantra.speechtext

import com.chmod777.itantra.speechtext.Voices.say
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberReaderTest {
    @Test fun phoneNumbersAreReadDigitByDigitInEveryLanguage() {
        for (language in Voices.languages) {
            val digit: (Int) -> String = SpokenWordTables.all[language]?.let { w -> { d: Int -> w.units[d] } } ?: { d -> EnglishNumberWords.digits("$d") }
            val want = listOf("98765", "43210").joinToString(", ") { g -> g.map { digit(it - '0') }.joinToString(" ") }
            for (typed in listOf("9876543210", "98765 43210", "98765-43210")) assertEquals("$language $typed", want, say(language, typed))
            assertTrue(language, say(language, "+919876543210").endsWith(want))
        }
    }

    @Test fun phoneNumbersInNativeDigits() {
        assertEquals(say("bn", "9876543210"), say("bn", "৯৮৭৬৫৪৩২১০"))
        assertEquals(say("hi", "9876543210"), say("hi", "९८७६५४३२१०"))
    }

    @Test fun helplinesAndCodes() {
        assertEquals("एक शून्य आठ पर कॉल करें", say("hi", "108 पर कॉल करें"))
        assertEquals("एक सौ आठ लोग", say("hi", "108 लोग"))
        assertEquals("ओ टी पी चार आठ दो नौ एक तीन", say("hi", "OTP 482913"))
        assertEquals("Call one one two", say("en", "Call 112"))
    }

    @Test fun clockTimes() {
        assertEquals("शाम पाँच बजकर तीस मिनट मिलिए", say("hi", "शाम 5:30 बजे मिलिए"))
        assertEquals("सुबह दस बजे", say("hi", "10:00 AM"))
        assertEquals("शाम छह बजे", say("hi", "6 pm"))
        assertEquals("రాత్రి", say("te", "11 pm").substringBefore(' '))
        assertEquals("సాయంత్రం ఐదు ముప్పై గంటలకు", say("te", "సాయంత్రం 5:30 గంటలకు"))
        assertEquals("five thirty pee em", say("en", "5:30 PM"))
        assertEquals("Come at nine ay em. Bring water.", say("en", "Come at 9 AM. Bring water."))
        assertEquals("nine pee em", say("en", "9 p.m."))
        assertEquals("nine oh five", say("en", "9:05"))
    }

    @Test fun money() {
        assertEquals("एक हज़ार दो सौ पचास रुपये", say("hi", "₹1,250"))
        assertEquals("पैंतालीस रुपये पचहत्तर पैसे", say("hi", "Rs. 45.75"))
        assertEquals("पाँच लाख रुपये", say("hi", "₹5 लाख"))
        assertEquals("पाँच सौ रुपये", say("hi", "500/-"))
        assertEquals("forty five thousand rupees", say("en", "Rs. 45,000/-"))
        assertEquals("five dollars twenty five cents", say("en", "$5.25"))
        assertEquals("ഒരു രൂപ", say("ml", "₹1"))
    }

    @Test fun datesDecimalsMinusAndMeasures() {
        assertEquals("पंद्रह अगस्त दो हज़ार छब्बीस", say("hi", "15/08/2026"))
        assertEquals("fifteenth August twenty twenty six", say("en", "2026-08-15"))
        assertEquals("बारह दशमलव पाँच", say("hi", "12.5"))
        assertEquals("माइनस पाँच डिग्री सेल्सियस", say("hi", "-5°C"))
        assertEquals("सात किलोमीटर", say("hi", "7 km"))
        assertEquals("चार जी", say("hi", "4G"))
        assertEquals("three point seven five metres", say("en", "3.75 m"))
        assertEquals("अस्सी प्रतिशत", say("hi", "80%"))
        assertEquals("ten-fifteen men", say("en", "10-15 men"))
    }

    @Test fun aNativeEndingStaysAttached() {
        assertEquals("পঁচিশটি কম্বল", say("bn", "২৫টি কম্বল"))
    }

    @Test fun noDigitSurvivesAndNoneIsLostInAnyShape() {
        val shapes = listOf("7", "0", "42", "100", "2026", "12345", "1,23,456", "3.14", "5:45", "5:45 pm", "₹99", "$7.5", "45%", "1/2", "7/9", "31/12/2025", "2025-12-31",
            "9876543210", "+91 98765 43210", "1800-180-1234", "192.168.1.10", "B12", "12B", "3rd", "10-15", "-4", "37.5°C", "2km", "99999999999999999999", "00:00", "24:00", "13:61", "99/99/9999", "1.", "#5", "5x3")
        for (language in Voices.languages) for (shape in shapes) {
            val spoken = Voices.cleaner(language).clean(shape)
            val text = spoken.chunks.joinToString(" ")
            assertTrue("$language $shape -> nothing", text.any { it.isLetter() })
            assertFalse("$language $shape -> $text", text.any { it.isDigit() })
            assertTrue("$language $shape lost ${spoken.unspoken}", spoken.unspoken.isEmpty())
        }
    }
}
