package com.chmod777.itantra.rules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TestRingTest {
    private var rings = 0
    private var ringing = false
    private val test = TestRing(PlanConfig.DEFAULT, ring = { rings++; ringing = true }, isRinging = { ringing }, stop = { ringing = false })

    @Test
    fun `it counts 5, 4, 3, 2, 1 and then rings`() = runTest {
        val job = launch { test.run() }
        for (left in 5 downTo 1) {
            runCurrent()
            assertEquals(TestRing.Step.Counting(left), test.step.value)
            assertEquals(0, rings)
            advanceTimeBy(1_000)
        }
        runCurrent()
        assertEquals(TestRing.Step.Ringing, test.step.value)
        assertEquals(1, rings)
        job.cancel()
    }

    @Test
    fun `it can be used again after it rang out, and after Stop`() = runTest {
        test.run()
        assertEquals(TestRing.Step.Ready, test.step.value)
        assertEquals(false, ringing)
        val job = launch { test.run() }
        advanceTimeBy(6_000)
        assertEquals(2, rings)
        ringing = false
        advanceTimeBy(300)
        assertEquals("Stop makes it ready at once", TestRing.Step.Ready, test.step.value)
        job.join()
    }

    @Test
    fun `a second tap does not start a second ring`() = runTest {
        val first = launch { test.run() }
        advanceTimeBy(2_000)
        test.run()
        first.join()
        assertEquals(1, rings)
    }

    @Test
    fun `it is ready again even when the ring fails`() = runTest {
        val broken = TestRing(PlanConfig.DEFAULT, ring = { error("no sound") }, isRinging = { true }, stop = {})
        runCatching { broken.run() }
        assertEquals(TestRing.Step.Ready, broken.step.value)
    }
}
