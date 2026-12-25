package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class TextLanguageTest {
    @Test
    fun `each script gets its own voice whatever was selected`() {
        mapOf(
            "मुझे मदद चाहिए" to "hi", "મને મદદ જોઈએ" to "gu", "ನನಗೆ ಸಹಾಯ ಬೇಕು" to "kn", "എനിക്ക് സഹായം വേണം" to "ml",
            "எனக்கு உதவி வேண்டும்" to "ta", "నాకు సహాయం కావాలి" to "te", "ମୋତେ ସାହାଯ୍ୟ ଦରକାର" to "or", "আমার সাহায্য দরকার।" to "bn",
            "I need help" to "en",
        ).forEach { (text, expected) -> assertEquals(text, expected, TextLanguage.of(text, "en")) }
    }

    @Test
    fun `hindi and marathi share a script, so the chosen language decides`() {
        assertEquals("mr", TextLanguage.of("मदत", "mr"))
        assertEquals("hi", TextLanguage.of("मदद", "hi"))
    }

    @Test
    fun `marathi is recognised by its own words when neither was chosen`() {
        assertEquals("mr", TextLanguage.of("मला मदत पाहिजे", "en"))
        assertEquals("mr", TextLanguage.of("शाळेजवळ या", "ta"))
        assertEquals("hi", TextLanguage.of("जल्दी आओ", "en"))
    }

    @Test
    fun `an english word inside an indian sentence does not change the voice`() {
        assertEquals("ta", TextLanguage.of("உதவி hospital emergency ward", "en"))
    }

    @Test
    fun `roman letters go to the english voice because no indian voice can read them`() {
        assertEquals("en", TextLanguage.of("jaldi aao", "hi"))
    }

    @Test
    fun `digits and marks alone keep the chosen language`() {
        assertEquals("kn", TextLanguage.of("98450 12345!", "kn"))
        assertEquals("bn", TextLanguage.of("।", "bn"))
    }
}
