package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.SoundArbiter.Phone
import com.chmod777.itantra.rules.SoundArbiter.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SoundArbiterTest {
    private val arbiter = SoundArbiter(PlanConfig.DEFAULT)
    private val idle = Phone(inCall = false, dictatingSinceMs = null)
    private val all = SoundKind.entries.reversed().mapIndexed { i, kind -> Request(kind.name, kind, i * 1L) }

    @Test
    fun `the higher sound wins, in the agreed order`() {
        val left = all.toMutableList()
        val order = generateSequence { arbiter.winner(left, idle, 100)?.also { left -= it } }.map { it.kind }.toList()
        assertEquals(listOf(SoundKind.OWN_SOS, SoundKind.RESPONDER_ALARM, SoundKind.PRIORITY_RING, SoundKind.SPEECH, SoundKind.CHIME, SoundKind.PREVIEW), order)
    }

    @Test
    fun `a real phone call silences everything`() = assertNull(arbiter.winner(all, Phone(true, null), 1_000_000))

    @Test
    fun `while dictating only a first responder alarm breaks in, after twenty seconds`() {
        val dictating = Phone(inCall = false, dictatingSinceMs = 0)
        val waiting = listOf(Request("sos", SoundKind.RESPONDER_ALARM, 5_000), Request("papa", SoundKind.PRIORITY_RING, 0))
        assertNull(arbiter.winner(waiting, dictating, 24_999))
        assertEquals("sos", arbiter.winner(waiting, dictating, 25_000)!!.id)
        assertEquals("sos", arbiter.winner(waiting, idle, 5_000)!!.id)
    }
}
