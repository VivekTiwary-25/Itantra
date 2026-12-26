package com.chmod777.itantra.speechtext

import org.junit.Assert.assertEquals
import org.junit.Test

class DigitWriterTest {
    private fun en(text: String) = DigitWriter("en").write(text)
    private fun hi(text: String) = DigitWriter("hi").write(text)

    @Test
    fun `phone numbers`() {
        assertEquals("Call 9876543210 now.", en("Call nine eight seven six five four three two one zero now."))
        assertEquals("Call 9988776655", en("Call double nine double eight, double seven double six double five"))
        assertEquals("मेरा नंबर 9876543210 है", hi("मेरा नंबर नौ आठ सात छह पाँच चार तीन दो एक शून्य है"))
        assertEquals("Dial 108", en("Dial one zero eight"))
        assertEquals("एम्बुलेंस के लिए 108 मिलाओ", hi("एम्बुलेंस के लिए एक शून्य आठ मिलाओ"))
    }

    @Test
    fun `amounts of rupees`() {
        assertEquals("I need ₹250.", en("I need two hundred and fifty rupees."))
        assertEquals("₹2,50,000 please", en("Two lakh fifty thousand rupees please"))
        assertEquals("मुझे ₹500 चाहिए", hi("मुझे पाँच सौ रुपये चाहिए"))
        assertEquals("another spelling", "₹1,225 दो", hi("एक हजार दो सौ पच्चीस रुपए दो"))
        assertEquals("আমার ₹500 লাগবে", DigitWriter("bn").write("আমার পাঁচশো টাকা লাগবে"))
    }

    @Test
    fun `clock times`() {
        assertEquals("Come at 5:30 pm.", en("Come at five thirty pm."))
        assertEquals("Come at 5:05 PM", en("Come at five oh five PM"))
        assertEquals("at 5 o'clock", en("at five o'clock"))
        assertEquals("at 5:30, not 4:45", en("at half past five, not quarter to five"))
        assertEquals("शाम 5:30 पर आना", hi("शाम पाँच बजकर तीस मिनट पर आना"))
        assertEquals("सुबह 6 बजे", hi("सुबह छह बजे"))
        assertEquals("5:30 बजे और 4:45 बजे", hi("साढ़े पाँच बजे और पौने पाँच बजे"))
        assertEquals("1:30 बजे", hi("डेढ़ बजे"))
    }

    @Test
    fun `it leaves everything that could mean something else`() {
        for (text in listOf(
            "two three hundred rupees", "two, three hundred rupees", "ten and fifty rupees", "two and a half lakh rupees", "three point five lakh rupees",
            "a few thousand rupees", "one two three go", "two people are hurt", "no one came", "number five am I", "five thirty", "twenty nine eight seven six five four three",
            "twenty five pm", "You and I", "5 hundred rupees", "nine eight seven", "", "...",
        )) assertEquals(text, en(text))
        for (text in listOf(
            "दो तीन सौ रुपये", "डेढ़ सौ रुपये", "साढ़े तीन हज़ार रुपये", "कुछ हज़ार रुपये", "पाँच छह बजे", "दो लोग घायल हैं", "एक दो तीन", "वापस कर दो पाँच सौ रुपये", "मुझे पानी दो",
        )) assertEquals(text, hi(text))
        assertEquals("five hours thirty minutes, or half past five", "ఐదు గంటల ముప్పై నిమిషాలు", DigitWriter("te").write("ఐదు గంటల ముప్పై నిమిషాలు"))
        assertEquals("five pieces, or five o'clock", "পাঁচটা বই", DigitWriter("bn").write("পাঁচটা বই"))
    }

    @Test
    fun `every amount comes back as the same number in every language`() {
        val amounts = (1L..1_000L) + (1..99).flatMap { listOf(it * 1_000L, it * 1_000L + 1, it * 100_000L, it * 100_000L + 1_250, it * 10_000_000L) } + listOf(1_00_00_001L, 12_34_56_789L)
        for (language in SpokenWordTables.all.keys + "en") {
            val writer = DigitWriter(language)
            val w = SpokenWordTables.all[language]
            val words = w?.let(::IndianNumberWords) ?: EnglishNumberWords
            val wrong = amounts.filter { n -> writer.write("${words.quantity("$n")} ${w?.rupees ?: "rupees"}").filter(Char::isDigit) != "$n" }
            assertEquals(language, emptyList<Long>(), wrong)
        }
    }

    @Test
    fun `every phone number and every time comes back in every language`() {
        for (language in SpokenWordTables.all.keys + "en") {
            val writer = DigitWriter(language)
            val w = SpokenWordTables.all[language]
            val words = w?.let(::IndianNumberWords) ?: EnglishNumberWords
            assertEquals(language, "9876543210", writer.write(words.digits("9876543210")))
            if (w == null || !w.oClock.startsWith(" ")) continue
            val part = w.dayPartsTyped.first()
            for (hour in 1..12) for (minute in listOf(1, 5, 15, 30, 45, 59)) {
                if (hour == 1 && w.hourOne != null) continue
                val said = "$part ${words.quantity("$hour")}${w.hourJoin}${if (minute == 1) w.one + w.minute else words.quantity("$minute") + w.minutes}"
                assertEquals("$language $said", "$part $hour:${minute.toString().padStart(2, '0')}", writer.write(said))
            }
        }
    }
}
