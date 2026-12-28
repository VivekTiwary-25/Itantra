package com.chmod777.itantra.speechtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameHintsTest {
    private fun own(vararg names: String) = NameHints.words(names.toList()) - NameHints.words(emptyList()).toSet()

    @Test
    fun `the words of a contact's name, each on its own, as the model writes them`() {
        assertEquals(listOf("Kishore", "Deshpande"), own("Kishore Deshpande"))
        assertEquals("typed without capitals, or only with them", listOf("Harish", "Meenakshi"), own("harish", "MEENAKSHI"))
        assertEquals("once is enough", listOf("Harish"), own("Harish", "harish ", "Harish"))
    }

    @Test
    fun `very short names and ordinary English words stay out`() {
        assertEquals(emptyList<String>(), own("Om", "Raj", "J.", "Will", "Grace", "Hope", "Mark", "Sunny", "Mother", "Doctor", "Police Help"))
        assertEquals("only the ordinary part of a name goes", listOf("Lakshmi"), own("Aunty Lakshmi Home"))
    }

    /** The engine reads / : # and @ as orders, and writes what it cannot spell into Android's log. */
    @Test
    fun `nothing but plain letters ever reaches the engine`() {
        val odd = own("Harish/Kishore", "Vikram:9.0", "Kabir #0.5", "Priya@work", "हरीश", "Ravi😀", "9876543210", "José Álvarez", "Jean-Luc", "O'Neil", "\n\t", "Zoë", "Müller")
        assertTrue(odd.toString(), odd.all { word -> word.all { it in 'A'..'Z' || it in 'a'..'z' } })
        assertTrue(odd.containsAll(listOf("Harish", "Kishore", "Vikram", "Kabir", "Priya", "Alvarez", "Muller")))
        assertFalse(NameHints.line(listOf("Vikram:9.0", "a/b")).contains(Regex("[^A-Za-z/]")))
    }

    @Test
    fun `cities are always in, and none of them is an ordinary word`() {
        val always = NameHints.words(emptyList())
        assertTrue(always.containsAll(listOf("Bengaluru", "Lucknow", "Coimbatore")))
        assertTrue(always.size in 40..150)
        assertEquals("each only once", always.size, always.map { it.lowercase() }.distinct().size)
    }

    @Test
    fun `a very long contact list has a limit, and the cities stay`() {
        val many = NameHints.words((0 until 5_000).map { "Name" + ('a' + it % 26) + ('a' + it / 26 % 26) + ('a' + it / 676) + "ur" })
        assertTrue(many.size <= NameHints.MOST_WORDS)
        assertTrue("Lucknow" in many)
    }

    @Test
    fun `the list of pieces is made from the model's own, each with minus its number`() {
        assertEquals("▁t\t-1\n▁th\t-2\nX\t-1023\n", NameHints.pieces(listOf("<unk> 0", "▁t 1", "▁th 2", "X 1023", "<blk> 1024", "")).replace("<unk>\t0\n", ""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a file that is something else is refused`() {
        NameHints.pieces(listOf("this is no token list"))
    }
}
