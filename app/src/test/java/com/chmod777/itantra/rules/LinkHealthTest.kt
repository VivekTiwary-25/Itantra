package com.chmod777.itantra.rules

import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.LinkHealth.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkHealthTest {
    private val config = ProtocolConfig.DEFAULT
    private var now = 1_000_000L
    private var heard = 0L
    private val health = LinkHealth(config, now)

    /** Seconds until the connection was ended, or null. [answerAfterS]: null when nothing comes back. */
    private fun run(seconds: Int, answerAfterS: Int?, sendingMs: Long = 40): Int? {
        var answerAt: Long? = null
        repeat(seconds) { second ->
            now += 1_000
            answerAt?.let { if (now >= it) { heard = now; answerAt = null; health.onAnswer() } }
            when (health.tick(now, heard)) {
                Step.END -> return second + 1
                Step.ASK -> {
                    questions++
                    now += sendingMs
                    health.onAsking()
                    health.onAsked(now, sendingMs)
                    if (answerAfterS != null) answerAt = now + answerAfterS * 1_000L
                }
                Step.NOTHING -> Unit
            }
        }
        return null
    }
    private var questions = 0

    @Test
    fun anIdleConnectionIsAskedOnceAMinuteAndStaysOpen() {
        assertEquals(null, run(60 * 60, answerAfterS = 1))
        assertTrue("$questions questions in an hour", questions in 50..60)
    }

    @Test
    fun aDeadIdleConnectionEndsInLessThanTwoMinutes() = assertTrue(run(200, null)!! < 110)

    @Test
    fun anSosFindsOutInLessThanTwentySeconds() {
        run(30, 1)
        health.onSent(urgent = true)
        assertTrue(run(60, null)!! < 20)
    }

    @Test
    fun aMessageFindsOutInLessThanFortySeconds() {
        run(30, 1)
        health.onSent(urgent = false)
        assertTrue(run(60, null)!! < 40)
    }

    /** What it waits for may come from a phone that asks nothing itself. */
    @Test
    fun withAnSosADeadConnectionEndsInAboutTwentySeconds() {
        run(30, 1)
        var ended = 0
        for (second in 1..60) {
            now += 1_000
            when (health.tick(now, heard, mustWork = true)) {
                Step.ASK -> { health.onAsking(); health.onAsked(now, 40) }
                Step.END -> { ended = second; break }
                Step.NOTHING -> Unit
            }
        }
        assertTrue("$ended", ended in 1..21)
    }

    @Test
    fun oneLostAnswerIsAskedForAgain() {
        run(59, null)
        assertEquals(null, run(4, null))
        assertEquals(null, run(30, 1))
    }

    /** Beside music or a call one write can take four seconds, and the answer needs two of them and its turn. */
    @Test
    fun slowIsNotDead() = assertEquals(null, run(60 * 30, answerAfterS = 20, sendingMs = 4_100))

    @Test
    fun anAnswerBehindALongMessageIsWaitedFor() {
        run(59, 1)
        repeat(12) {
            now += 1_000
            heard = now
            if (health.tick(now, heard) == Step.ASK) { health.onAsking(); health.onAsked(now, 40) }
        }
        assertEquals(1, health.asked)
    }

    /** The other phone may still be heard while it hears nothing. That must not go on for ever. */
    @Test
    fun hearingTheOtherPhoneIsNoAnswer() {
        var ended = false
        repeat(120) {
            now += 1_000
            heard = now
            when (health.tick(now, heard)) {
                Step.ASK -> { health.onAsking(); health.onAsked(now, 40) }
                Step.END -> ended = true
                Step.NOTHING -> Unit
            }
        }
        assertTrue(ended)
    }

    @Test
    fun aPhoneThatSleptHasNotWaited() {
        run(61, null)
        now += 210_000
        assertEquals(Step.NOTHING, health.tick(now, heard))
        health.onAnswer()
        assertEquals(null, run(50, 1))
    }

    @Test
    fun whatIsSentAfterAQuestionNeedsAnotherOne() {
        run(61, null)
        health.onSent(urgent = true)
        health.onAnswer()
        questions = 0
        run(5, null)
        assertEquals(1, questions)
    }
}
