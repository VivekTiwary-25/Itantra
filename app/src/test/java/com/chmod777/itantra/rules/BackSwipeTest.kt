package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.BackSwipe.Is
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackSwipeTest {
    private val swipe = BackSwipe(edge = 20f, slop = 10f, goesBackAfter = 80f, holdMs = 300)

    @Test
    fun `a swipe from the left edge goes back`() {
        assertEquals(Is.UNDECIDED, swipe.down(5f, 400f, 0))
        assertEquals(Is.UNDECIDED, swipe.moved(12f, 401f, 20))
        assertEquals(Is.SWIPE, swipe.moved(40f, 405f, 60))
        assertEquals(Is.SWIPE, swipe.moved(100f, 420f, 120))
        assertTrue(swipe.up())
        assertFalse("only once", swipe.up())
    }

    @Test
    fun `too short, or pulled back, stays`() {
        swipe.down(5f, 400f, 0)
        swipe.moved(60f, 400f, 60)
        assertFalse(swipe.up())
        swipe.down(5f, 400f, 0)
        swipe.moved(150f, 400f, 60)
        swipe.moved(30f, 400f, 200)
        assertFalse(swipe.up())
    }

    @Test
    fun `it has to start at the edge`() {
        assertEquals(Is.SOMETHING_ELSE, swipe.down(30f, 400f, 0))
        assertEquals(Is.SOMETHING_ELSE, swipe.moved(200f, 400f, 60))
        assertFalse(swipe.up())
    }

    @Test
    fun `scrolling, a slanted move and a move to the left are not a swipe`() {
        swipe.down(5f, 400f, 0)
        assertEquals(Is.SOMETHING_ELSE, swipe.moved(8f, 380f, 30))
        assertEquals("it stays that way", Is.SOMETHING_ELSE, swipe.moved(150f, 380f, 60))
        swipe.down(15f, 400f, 0)
        assertEquals(Is.SOMETHING_ELSE, swipe.moved(2f, 400f, 30))
        swipe.down(5f, 400f, 0)
        assertEquals("not clear yet", Is.UNDECIDED, swipe.moved(20f, 391f, 30))
    }

    @Test
    fun `a finger that rests first is holding the SOS button or selecting text`() {
        swipe.down(5f, 400f, 0)
        assertEquals(Is.UNDECIDED, swipe.moved(6f, 401f, 200))
        assertEquals(Is.SOMETHING_ELSE, swipe.moved(6f, 401f, 300))
        assertEquals(Is.SOMETHING_ELSE, swipe.moved(150f, 401f, 700))
        assertFalse(swipe.up())
    }
}
