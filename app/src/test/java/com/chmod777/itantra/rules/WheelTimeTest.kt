package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelTimeTest {
    @Test
    fun `every minute of the day can be shown and read back`() {
        for (twelve in listOf(false, true)) for (minute in 0 until 24 * 60) {
            val time = WheelTime(minute, twelve)
            val wheels = time.wheels()
            assertEquals(if (twelve) 5 else 4, wheels.size)
            wheels.forEachIndexed { i, wheel ->
                assertTrue(wheel.chosen in wheel.options.indices)
                assertEquals("turning a wheel to where it is changes nothing", time, time.turned(i, wheel.chosen))
            }
        }
    }

    @Test
    fun `no turn of any wheel makes a time that does not exist, and the wheel shows what was chosen`() {
        for (twelve in listOf(false, true)) for (minute in 0 until 24 * 60) {
            val time = WheelTime(minute, twelve)
            time.wheels().forEachIndexed { i, wheel ->
                for (option in wheel.options.indices) {
                    val next = time.turned(i, option)
                    assertTrue("$time wheel $i option $option", next.minuteOfDay in 0 until 24 * 60)
                    assertEquals(option, next.wheels()[i].chosen)
                }
            }
        }
    }

    @Test
    fun `the hour stops at 23, and at 12 with AM and PM`() {
        assertEquals("23:30", WheelTime(17 * 60 + 30, false).turned(0, 2).toString())
        assertEquals(listOf("0", "1", "2", "3"), WheelTime(22 * 60, false).wheels()[1].options)
        // 9:15 in the morning with a 1 in front would be 19. It stays in the morning, at the last hour there is.
        assertEquals("12:15 AM", WheelTime(9 * 60 + 15, true).turned(0, 1).toString())
        assertEquals(listOf("0", "1", "2"), WheelTime(11 * 60, true).wheels()[1].options)
        assertEquals("1:00 AM", WheelTime(10 * 60, true).turned(0, 0).toString())
    }

    @Test
    fun `midnight and noon read as people say them`() {
        assertEquals("12:00 AM", WheelTime(0, true).toString())
        assertEquals("12:00 PM", WheelTime(12 * 60, true).toString())
        assertEquals("00:00", WheelTime(0, false).toString())
        assertEquals("12:05 PM", WheelTime(5, true).turned(4, 1).toString())
        assertEquals("10:00 PM", WheelTime(10 * 60, true).turned(4, 1).toString())
    }

    @Test
    fun `hours that pass midnight say so and hold on both sides of it`() {
        val night = DayWindow(22 * 60, 7 * 60)
        assertEquals("9 hours, until the next day", night.inWords())
        assertTrue(23 * 60 in night)
        assertTrue(3 * 60 in night)
        assertFalse(12 * 60 in night)
        assertEquals("1 hour 30 minutes", DayWindow(13 * 60, 14 * 60 + 30).inWords())
        assertEquals("2 hours", DayWindow(22 * 60, 0).inWords())
        assertEquals("Both times are the same, so this never applies.", DayWindow(60, 60).inWords())
    }
}
