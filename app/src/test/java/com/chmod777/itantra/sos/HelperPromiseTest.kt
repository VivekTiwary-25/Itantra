package com.chmod777.itantra.sos

import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.sos.HelperPromise.State.COMING
import com.chmod777.itantra.sos.HelperPromise.State.RELEASED
import org.junit.Assert.assertEquals
import org.junit.Test

class HelperPromiseTest {
    private val config = PlanConfig.DEFAULT
    private val limit = config.helperPromptAfterMs + config.helperAnswerWindowMs
    private val promise = HelperPromise(config, 0)

    @Test
    fun `a short loss of the connection is no answer to Still going`() {
        promise.linkLost(100_000)
        promise.linkBack(103_000)
        assertEquals(COMING, promise.stateAt(limit - 1))
        assertEquals(RELEASED, promise.stateAt(limit))
    }

    @Test
    fun `whoever was away when the time ran out still gets the time to answer, once`() {
        promise.linkLost(limit - 20_000)
        promise.linkBack(limit + 20_000)
        val until = limit + 20_000 + config.helperAnswerWindowMs
        assertEquals(COMING, promise.stateAt(until - 1))
        promise.linkLost(until - 5_000)
        promise.linkBack(until - 4_000)
        assertEquals("a connection that comes and goes does not hold the person for ever", RELEASED, promise.stateAt(until))
        promise.renewed(until)
        assertEquals(COMING, promise.stateAt(until + limit - 1))
    }
}
