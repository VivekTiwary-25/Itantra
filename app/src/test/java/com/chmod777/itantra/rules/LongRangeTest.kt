package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.LongRangeLink.End
import com.chmod777.itantra.rules.LongRangeLink.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LongRangeTest {
    private val config = PlanConfig.DEFAULT
    private var now = 1_000_000L

    private fun link(caller: Boolean = true) = LongRangeLink(config, caller)
    /** What it does in the next [seconds], without the seconds in which it does nothing. */
    private fun LongRangeLink.steps(seconds: Int) = (1..seconds).map { now += 1_000; tick(now) }.filter { it != Step.NOTHING }

    @Test
    fun `with the switch off nothing is asked, ever`() {
        val link = link()
        link.agreed(false)
        assertEquals(emptyList<Step>(), link.steps(600))
        assertFalse(link.inUse == LinkPhy.LONG)
    }

    @Test
    fun `before the other phone has said that it wants it, nothing is asked`() = assertEquals(emptyList<Step>(), link().steps(60))

    @Test
    fun `only the phone that called asks, or both would ask at once`() {
        assertEquals(0, link(caller = false).also { it.agreed(true) }.steps(60).count { it == Step.ASK_LONG })
        assertEquals(Step.ASK_LONG, link().also { it.agreed(true) }.steps(1).single())
    }

    @Test
    fun `what the radio says counts, not what was asked for`() {
        val link = link()
        link.agreed(true)
        link.steps(1)
        assertEquals("asking is not having", LinkPhy.UNKNOWN, link.inUse)
        link.onPhy(sendsCoded = true, hearsCoded = false)
        assertEquals("one direction is not enough", LinkPhy.NORMAL, link.inUse)
        link.onPhy(sendsCoded = true, hearsCoded = true)
        assertEquals(LinkPhy.LONG, link.inUse)
        assertEquals("nothing is left to do", emptyList<Step>(), link.steps(600))
    }

    @Test
    fun `without an answer it looks for itself, asks a few times and then stays normal`() {
        val link = link()
        link.agreed(true)
        val steps = link.steps(300)
        assertEquals(config.longRangeAsks, steps.count { it == Step.ASK_LONG })
        assertEquals(config.longRangeAsks, steps.count { it == Step.READ })
        assertTrue(link.gaveUp)
    }

    @Test
    fun `a phone that says yes and stays normal is not asked for ever`() {
        val link = link()
        link.agreed(true)
        var asked = 0
        repeat(300) { now += 1_000; if (link.tick(now) == Step.ASK_LONG) { asked++; link.onPhy(false, false) } }
        assertEquals(config.longRangeAsks, asked)
        assertEquals(LinkPhy.NORMAL, link.inUse)
    }

    /** The other phone may have been switched off meanwhile. Asking again would undo what its user chose. */
    @Test
    fun `after the other side went back to normal it is left alone`() {
        val link = link()
        link.agreed(true)
        link.steps(1)
        link.onPhy(true, true)
        link.onPhy(false, false)
        assertEquals(emptyList<Step>(), link.steps(300))
    }

    @Test
    fun `switching it off goes back to normal, on either side`() {
        for (caller in listOf(true, false)) {
            val link = link(caller)
            link.agreed(true)
            link.onPhy(true, true)
            link.agreed(false)
            assertEquals(Step.ASK_NORMAL, link.steps(1).single())
            link.onPhy(false, false)
            assertEquals(emptyList<Step>(), link.steps(60))
        }
    }

    // ---------------------------------------------------- a phone on which the change itself breaks the connection

    @Test
    fun `switched off and on again it asks again, also after it had given up`() {
        val link = link()
        link.agreed(true)
        assertEquals(config.longRangeAsks, link.steps(120).count { it == Step.ASK_LONG })
        assertTrue(link.gaveUp)
        link.agreed(false)
        link.steps(5)
        link.agreed(true)
        assertEquals(Step.ASK_LONG, link.steps(1).single())
        link.onPhy(sendsCoded = true, hearsCoded = true)
        assertEquals(LinkPhy.LONG, link.inUse)
    }

    @Test
    fun `its own way back to normal, reported late, is not taken for the other phone's wish`() {
        val link = link()
        link.agreed(true)
        link.steps(1)
        link.onPhy(sendsCoded = true, hearsCoded = true)
        link.agreed(false)
        assertEquals(listOf(Step.ASK_NORMAL), link.steps(1))
        link.agreed(true)
        link.onPhy(sendsCoded = false, hearsCoded = false)
        assertFalse(link.gaveUp)
        assertEquals(Step.ASK_LONG, link.steps(1).single())
        // But the next time it is the other phone.
        link.onPhy(sendsCoded = true, hearsCoded = true)
        link.onPhy(sendsCoded = false, hearsCoded = false)
        assertTrue(link.gaveUp)
    }

    @Test
    fun `a phone whose connections break while changing is left normal for a while`() {
        val trouble = LongRangeTrouble(config)
        trouble.onEnded("a", End.BY_THE_CHANGE, now)
        assertTrue("once can be chance", trouble.mayAsk("a", now))
        trouble.onEnded("a", End.BY_THE_CHANGE, now)
        assertFalse(trouble.mayAsk("a", now))
        assertTrue("others are not meant", trouble.mayAsk("b", now))
        assertTrue(trouble.mayAsk("a", now + config.longRangeRestMs))
    }

    /** Walking away breaks connections too. That must not take long range away. */
    @Test
    fun `an ordinary break says nothing about long range`() {
        val trouble = LongRangeTrouble(config)
        repeat(20) { trouble.onEnded("a", End.NOTHING, now) }
        assertTrue(trouble.mayAsk("a", now))
        trouble.onEnded("a", End.BY_THE_CHANGE, now)
        trouble.onEnded("a", End.WORKED, now)
        trouble.onEnded("a", End.BY_THE_CHANGE, now)
        assertTrue("it worked in between", trouble.mayAsk("a", now))
    }

    @Test
    fun `a break soon after the change is blamed on it, also when long range was reported`() {
        val link = link()
        link.agreed(true)
        assertEquals("nothing was asked yet", End.NOTHING, link.end(now))
        link.steps(1)
        assertEquals(End.BY_THE_CHANGE, link.end(now + 1_000))
        link.onPhy(true, true)
        assertEquals("some phones say yes, and then nothing gets through", End.BY_THE_CHANGE, link.end(now + 5_000))
        assertEquals("later on, people walk away", End.WORKED, link.end(now + config.longRangeSettleMs))
    }

    @Test
    fun `the phone that was called looks once for itself`() {
        val link = link(caller = false)
        link.agreed(true)
        assertEquals(listOf(Step.READ), link.steps(300))
    }

    // ---------------------------------------------------- which of its two signals a phone was heard by

    /** The normal one is the one that every phone can answer. */
    @Test
    fun `the long signal is used only where the normal one is not heard`() {
        val ears = TwoSignals(config)
        assertFalse(ears.onlyLong(now))
        ears.onHeard(coded = true, now)
        assertTrue(ears.onlyLong(now))
        ears.onHeard(coded = false, now)
        assertFalse(ears.onlyLong(now))
        now += config.normalSignalFreshMs
        ears.onHeard(coded = true, now)
        assertTrue(ears.onlyLong(now))
    }

    // ---------------------------------------------------- the time limits

    @Test
    fun `a write on long range always gets the long limit`() {
        val patience = StepPatience(longMs = 15_000, shortMs = 5_000)
        repeat(5) { patience.onDone(60) }
        assertTrue("exactly as before without it", patience.limitMs(isNew = false) < 5_500)
        assertEquals(15_000, patience.limitMs(isNew = false, longRange = true))
    }

    @Test
    fun `an answer on long range may take longer, and only there`() {
        val limits = com.chmod777.itantra.protocol.ProtocolConfig.DEFAULT
        fun secondsToEnd(longRange: Boolean): Int {
            val health = LinkHealth(limits, 0)
            health.onSent(urgent = true)
            for (second in 1..200) when (health.tick(second * 1_000L, 0)) {
                LinkHealth.Step.ASK -> { health.onAsking(); health.onAsked(second * 1_000L, 40, longRange) }
                LinkHealth.Step.END -> return second
                LinkHealth.Step.NOTHING -> Unit
            }
            return 0
        }
        assertTrue(secondsToEnd(false) < 20)
        assertTrue(secondsToEnd(true) in 20..35)
    }
}
