package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeFactsTest {
    private val now = 1_000_000L
    private val facts = RangeFacts(LinkPhy.NORMAL, -70, MessageCount(3, 2, 1))

    @Test
    fun `sent is everything, arrived is only what the other phone confirmed`() {
        val since = 100L
        val messages = listOf(
            SentMessage(99, SentMessage.State.ARRIVED), // before the count began
            SentMessage(100, SentMessage.State.ARRIVED), SentMessage(200, SentMessage.State.WAITING), SentMessage(300, SentMessage.State.WAITING),
            SentMessage(300, SentMessage.State.GIVEN_UP),
        )
        assertEquals(MessageCount(sent = 4, arrived = 1, waiting = 2), MessageCount.of(messages, since))
        assertEquals(MessageCount(0, 0, 0), MessageCount.of(emptyList(), since))
    }

    @Test
    fun `the log gets a line when something changed, and one a minute otherwise`() {
        val log = RangeLog()
        assertTrue("the first one", log.isNews("a", facts, now))
        assertFalse(log.isNews("a", facts, now + 5_000))
        assertFalse("the signal always moves a little", log.isNews("a", facts.copy(signalDbm = -72), now + 10_000))
        assertTrue(log.isNews("a", facts.copy(signalDbm = -76), now + 15_000))
        assertTrue(log.isNews("a", facts.copy(signalDbm = -76, phy = LinkPhy.LONG), now + 20_000))
        assertTrue(log.isNews("a", facts.copy(signalDbm = -76, phy = LinkPhy.LONG, messages = MessageCount(4, 2, 2)), now + 25_000))
        assertTrue("another connection", log.isNews("b", facts, now + 25_000))
        assertTrue(log.isNews("a", facts.copy(signalDbm = -76, phy = LinkPhy.LONG, messages = MessageCount(4, 2, 2)), now + 25_000 + 60_000))
    }

    @Test
    fun `a signal that is lost or found is news`() {
        val log = RangeLog()
        log.isNews("a", facts, now)
        assertTrue(log.isNews("a", facts.copy(signalDbm = null), now + 1))
        assertTrue(log.isNews("a", facts, now + 2))
    }

    @Test
    fun `connections that are gone are forgotten`() {
        val log = RangeLog()
        log.isNews("a", facts, now)
        log.keepOnly(emptySet())
        assertTrue(log.isNews("a", facts, now + 1))
    }
}
