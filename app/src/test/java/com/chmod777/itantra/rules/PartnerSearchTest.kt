package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PartnerSearchTest {
    private val config = PlanConfig.DEFAULT
    private val search = PartnerSearch(config)

    @Test
    fun `the closest phones are visited first, a few at a time, and everyone gets a turn`() {
        val heard = mapOf("far" to -90, "near" to -40, "middle" to -60, "unknown" to null, "next" to -50)
        assertEquals(setOf("near", "next"), search.next(heard, 0))
        assertEquals("a visit is not cut short", setOf("near", "next"), search.next(heard, config.partnerVisitMs - 1))
        assertEquals(setOf("middle", "far"), search.next(heard, config.partnerVisitMs))
        assertEquals(setOf("unknown"), search.next(heard, 2 * config.partnerVisitMs))
        assertEquals("then again from the start", setOf("near", "next"), search.next(heard, 3 * config.partnerVisitMs))
    }

    @Test
    fun `a phone that is connected or gone makes way for the next at once`() {
        assertEquals(setOf("a", "b"), search.next(mapOf("a" to -40, "b" to -50, "c" to -60), 0))
        assertEquals(setOf("b", "c"), search.next(mapOf("b" to -50, "c" to -60), 1_000))
    }

    @Test
    fun `forty phones in a crowd are all visited within the time an invitation rings twice`() {
        val heard = (1..40).associate { "p$it" to -40 - it }
        val seen = mutableSetOf<String>()
        var now = 0L
        while (seen.size < 40) { seen += search.next(heard, now); now += 1_000 }
        assertTrue("$now", now <= 2 * config.liveInviteMs)
        assertEquals("the twelve closest within half a minute", true, 12 / config.partnerVisits * config.partnerVisitMs <= 30_000)
    }

    @Test
    fun `with nobody near there is nobody to visit`() {
        assertEquals(emptySet<String>(), search.next(emptyMap(), 0))
    }
}
