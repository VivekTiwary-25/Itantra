package com.chmod777.itantra.rules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SosLightTest {
    private val config = PlanConfig.DEFAULT

    @Test
    fun `never more than two flashes in any second, also when alarms follow each other`() = runTest {
        val light = SosLight(config) { currentTime }
        val on = ArrayList<Long>()
        repeat(20) { round ->
            val job = launch { light.flash(30_000) { if (it) on += currentTime } }
            delay(100L + round * 137)
            job.cancelAndJoin()
        }
        assertTrue(on.size > 10)
        // So far apart that a screen which draws one of them half a second late still shows no third one in that second.
        assertTrue("$on", on.zip(on.drop(2)).all { (first, third) -> third - first - 500 >= 1_000 })
        assertTrue("$on", on.all { first -> on.count { it in first until first + 1_000 } <= 2 })
    }

    @Test
    fun `it is dark at the end, and dark at once when it is stopped`() = runTest {
        val light = SosLight(config) { currentTime }
        var lit = false
        light.flash(5_000) { lit = it }
        assertFalse(lit)
        assertTrue(currentTime in 5_000L..6_000L)
        val job = launch { light.flash(30_000) { lit = it } }
        while (!lit) delay(10)
        val stoppedAt = currentTime
        job.cancelAndJoin()
        assertFalse(lit)
        assertEquals(stoppedAt, currentTime)
    }

    @Test
    fun `it is dark when the flashlight breaks`() = runTest {
        val light = SosLight(config) { currentTime }
        val said = ArrayList<Boolean>()
        runCatching { light.flash(5_000) { said += it; if (it) error("busy") } }
        assertEquals(listOf(true, false), said)
    }
}
