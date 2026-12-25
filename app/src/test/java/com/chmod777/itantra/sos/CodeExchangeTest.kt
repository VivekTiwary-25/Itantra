package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Primitives
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeExchangeTest {
    private val session = Primitives.randomBytes(32)
    private val sos = Primitives.randomBytes(16)

    @Test
    fun `both phones show the same six digits`() {
        val asker = CodeExchange.forAsker(session, sos)
        val helper = CodeExchange.forHelper(session, sos)
        val nonce = helper.onCommit(asker.commit())!!
        assertTrue(helper.onReveal(asker.onNonce(nonce)!!))
        assertEquals(asker.code, helper.code)
        assertTrue(asker.code!!.matches(Regex("\\d{6}")))
    }

    @Test
    fun `the helper has no code before the reveal, so nothing can be tried in private`() {
        val asker = CodeExchange.forAsker(session, sos)
        val helper = CodeExchange.forHelper(session, sos)
        helper.onCommit(asker.commit())
        assertNull(helper.code)
        assertNull(asker.code)
    }

    @Test
    fun `a revealed number that was not committed to is refused`() {
        val asker = CodeExchange.forAsker(session, sos)
        val helper = CodeExchange.forHelper(session, sos)
        helper.onCommit(asker.commit())
        assertFalse(helper.onReveal(Primitives.randomBytes(32)))
        assertNull(helper.code)
        // The run is over: the honest value does not rescue it.
        assertFalse(helper.onReveal(asker.onNonce(Primitives.randomBytes(32))!!))
        assertNull(helper.code)
    }

    @Test
    fun `a second commitment or a second number ends the run`() {
        val asker = CodeExchange.forAsker(session, sos)
        val helper = CodeExchange.forHelper(session, sos)
        val nonce = helper.onCommit(asker.commit())!!
        assertNull(helper.onCommit(asker.commit()))
        assertNull(helper.code)
        asker.onNonce(nonce)
        assertNull(asker.onNonce(Primitives.randomBytes(32)))
        assertNull(asker.code)
    }

    @Test
    fun `someone in the middle with two sessions gets two unrelated codes`() {
        var same = 0
        repeat(2_000) {
            val asker = CodeExchange.forAsker(Primitives.randomBytes(32), sos)
            val helper = CodeExchange.forHelper(Primitives.randomBytes(32), sos)
            val toHelper = CodeExchange.forAsker(session, sos)
            val helperNonce = helper.onCommit(toHelper.commit())!!
            asker.onNonce(helperNonce)
            helper.onReveal(toHelper.onNonce(helperNonce)!!)
            if (asker.code != null && asker.code == helper.code) same++
        }
        assertTrue("matched $same times in 2000", same <= 2)
    }

    @Test
    fun `the code belongs to one incident`() {
        val nonce = Primitives.randomBytes(32)
        val a = CodeExchange.forAsker(session, sos).also { it.onNonce(nonce) }
        val b = CodeExchange.forAsker(session, Primitives.randomBytes(16)).also { it.onNonce(nonce) }
        assertNotEquals(a.code, b.code)
    }
}
