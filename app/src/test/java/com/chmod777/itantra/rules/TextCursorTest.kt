package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class TextCursorTest {
    @Test
    fun `the cursor stays at its word when text is added elsewhere`() {
        assertEquals(4, TextCursor.follow("come home", "come home quickly", 4))
        assertEquals("before it", 9, TextCursor.follow("come home", "please come home", 2))
        assertEquals(0, TextCursor.follow("come home", "come home quickly", 0))
    }

    @Test
    fun `it stands after words that went in at it`() {
        assertEquals("come to my ".length, TextCursor.follow("come home", "come to my home", 5))
        assertEquals("come home quickly".length, TextCursor.follow("come home", "come home quickly", 9))
        assertEquals(5, TextCursor.follow("", "hello", 0))
    }

    @Test
    fun `it never leaves the text`() {
        assertEquals(0, TextCursor.follow("come home", "", 9))
        assertEquals(3, TextCursor.follow("come home", "yes", 4))
    }

    @Test
    fun `a line behind the keyboard is scrolled into the window, and one that is seen is left alone`() {
        assertEquals("the keyboard took half of the window", 520, TextCursor.scrollFor(top = 900f, bottom = 1_000f, scroll = 0, window = 500, margin = 20f))
        assertEquals(300, TextCursor.scrollFor(top = 400f, bottom = 500f, scroll = 300, window = 500, margin = 20f))
        assertEquals("above it", 80, TextCursor.scrollFor(top = 100f, bottom = 200f, scroll = 300, window = 500, margin = 20f))
        assertEquals(0, TextCursor.scrollFor(top = 0f, bottom = 100f, scroll = 40, window = 500, margin = 20f))
        assertEquals("hardly any window", 950, TextCursor.scrollFor(top = 900f, bottom = 1_000f, scroll = 0, window = 50, margin = 20f))
    }
}
