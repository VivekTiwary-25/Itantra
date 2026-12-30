package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPaceTest {
    private var now = 1_000_000L
    private val pace = LinkPace(now)
    private var speed: LinkSpeed? = null
    private var why = ""
    private var ups = 0
    private var downs = 0
    private var asks = 0
    private var androidTakesIt = true

    private var greeting = false
    private var sending = false
    private var sos = false
    private var live = false

    /** What the connection does after everything that happens. */
    private fun set() {
        val change = pace.next(now) ?: return
        asks++
        pace.onAsked(now, change, androidTakesIt)
        if (!androidTakesIt) return
        speed = change.speed
        why = change.why
        if (change.speed == LinkSpeed.FAST) ups++ else downs++
    }

    private fun seconds(count: Int, each: (Int) -> Unit = {}) = repeat(count) { second ->
        now += 1_000
        each(second)
        pace.onTick(now, greeting, sending, sos, live)
        set()
    }

    private fun need(sos: Boolean = false) {
        pace.onNeeded(now, sos)
        set()
    }

    private fun piece(bytes: Int, complete: Boolean) {
        pace.onPiece(now, bytes, complete)
        set()
    }

    /** Connected, greeted and left alone until it is calm. */
    private fun calm() {
        set()
        seconds(20)
        assertEquals(LinkSpeed.BALANCED, speed)
        ups = 0
        downs = 0
        asks = 0
    }

    @Test
    fun itIsFastFromTheStart() {
        set()
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals("greeting", why)
    }

    @Test
    fun itCalmsDownTenSecondsAfterTheGreeting() {
        set()
        greeting = true
        seconds(25)
        assertEquals("however long the greeting takes", LinkSpeed.FAST, speed)
        greeting = false
        seconds(10)
        assertEquals("the first exchange comes now", LinkSpeed.FAST, speed)
        seconds(1)
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals("quiet", why)
        assertEquals(1, ups)
        assertEquals(1, downs)
    }

    /** Nobody asks anything of it while it is being made, and that can take long. */
    @Test
    fun aLongSetupDoesNotUseUpTheTimeAfterTheGreeting() {
        set()
        now += 30_000
        set()
        seconds(9)
        assertEquals(LinkSpeed.FAST, speed)
    }

    @Test
    fun itIsFastInTheMomentSomethingIsSent() {
        calm()
        need()
        assertEquals(LinkSpeed.FAST, speed)
        seconds(9)
        assertEquals(LinkSpeed.FAST, speed)
        seconds(1)
        assertEquals(LinkSpeed.BALANCED, speed)
    }

    @Test
    fun aLongMessageKeepsItFastUntilTenSecondsAfterItsLastPiece() {
        calm()
        need()
        sending = true
        seconds(60)
        assertEquals("one piece can hang for long", LinkSpeed.FAST, speed)
        sending = false
        seconds(9)
        assertEquals(LinkSpeed.FAST, speed)
        seconds(1)
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals(1, ups)
        assertEquals(1, downs)
    }

    @Test
    fun aLongMessageThatComesInMakesItFastAndKeepsItSo() {
        calm()
        seconds(30) { piece(512, complete = false) }
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals("receiving", why)
        piece(100, complete = true)
        seconds(10)
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals(1, ups)
        assertEquals(1, downs)
    }

    @Test
    fun theRegularListAndQuestionsChangeNothing() {
        calm()
        seconds(10 * 60) { second ->
            if (second % 30 == 0) repeat(16) {
                repeat(5) { piece(512, complete = false) }
                piece(362, complete = true)
            }
            if (second % 60 == 0) piece(60, complete = true)
            // The question itself, on its way in the moment of the tick.
            sending = second % 60 == 1
        }
        assertEquals(0, asks)
        assertEquals(LinkSpeed.BALANCED, speed)
    }

    @Test
    fun aPieceEveryNineSecondsKeepsItFast() {
        calm()
        seconds(90) { second -> if (second % 9 == 0) need() }
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals(1, ups)
        assertEquals(0, downs)
    }

    @Test
    fun oneNeedAMinuteIsOneChangeUpAndOneDown() {
        calm()
        seconds(5 * 60) { second -> if (second % 60 == 0) need() }
        assertEquals(5, ups)
        assertEquals(5, downs)
    }

    @Test
    fun itStaysFastDuringALiveSession() {
        calm()
        live = true
        seconds(120)
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals("live", why)
        live = false
        seconds(10)
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals(1, ups)
    }

    @Test
    fun anSosFrameMakesItFastAtOnceAndTheSosKeepsItFast() {
        calm()
        need(sos = true)
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals("sos", why)
        sos = true
        seconds(10 * 60)
        assertEquals(LinkSpeed.FAST, speed)
        sos = false
        seconds(9)
        assertEquals(LinkSpeed.FAST, speed)
        seconds(1)
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals(1, ups)
        assertEquals(1, downs)
    }

    /** A phone that was asleep for a while must not slow down in the middle of an SOS. */
    @Test
    fun anSosHoldsItAlsoWhenNobodyLookedForLong() {
        calm()
        sos = true
        seconds(1)
        now += 60_000
        piece(60, complete = true)
        assertEquals(LinkSpeed.FAST, speed)
    }

    @Test
    fun longRangeWinsOverEverything() {
        set()
        pace.onLongRange(now, true)
        set()
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals("long range", why)
        sos = true
        live = true
        need(sos = true)
        seconds(60) { piece(512, complete = false) }
        assertEquals(LinkSpeed.BALANCED, speed)
        assertEquals(1, downs)
    }

    @Test
    fun afterLongRangeItIsFastAgainAndThenCalm() {
        set()
        pace.onLongRange(now, true)
        set()
        seconds(60)
        pace.onLongRange(now, false)
        set()
        assertEquals(LinkSpeed.FAST, speed)
        seconds(10)
        assertEquals(LinkSpeed.BALANCED, speed)
    }

    @Test
    fun aRefusedChangeUpIsAskedForAgain() {
        calm()
        androidTakesIt = false
        need(sos = true)
        assertEquals(LinkSpeed.BALANCED, speed)
        androidTakesIt = true
        seconds(1)
        assertEquals(LinkSpeed.FAST, speed)
        assertEquals(2, asks)
    }

    @Test
    fun aRefusedChangeDownIsAskedForAgainButNotEverySecond() {
        set()
        androidTakesIt = false
        seconds(60)
        assertEquals(LinkSpeed.FAST, speed)
        assertTrue("$asks in a minute", asks in 3..7)
        androidTakesIt = true
        seconds(10)
        assertEquals(LinkSpeed.BALANCED, speed)
    }
}
