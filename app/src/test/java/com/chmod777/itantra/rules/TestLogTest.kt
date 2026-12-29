package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TestLogTest {
    private val now = 1_800_000_000_000
    private val hour = 3_600_000L
    private fun event(rest: String, at: Long = now - hour) = "{\"t_ns\":5,\"wall_ms\":$at,\"dev\":\"RMX3392-fff3\",\"run\":\"a-1\",\"ev\":\"x\"$rest}"

    @Test
    fun `an ordinary event stays as it is, without the phone's own label`() {
        assertEquals(
            "{\"t_ns\":5,\"wall_ms\":${now - hour},\"ev\":\"x\",\"link\":\"ble-c-da5204\",\"bytes\":28,\"ok\":true,\"cause\":\"gatt disconnected status=0\"}",
            TestLog.line(event(",\"link\":\"ble-c-da5204\",\"bytes\":28,\"ok\":true,\"cause\":\"gatt disconnected status=0\""), now),
        )
    }

    @Test
    fun `it holds the last 48 hours`() {
        assertNotNull(TestLog.line(event("", now - 47 * hour), now))
        assertNull(TestLog.line(event("", now - 49 * hour), now))
    }

    @Test
    fun `a field that nobody allowed does not get in, even when it is a mistake of ours`() {
        val out = TestLog.line(event(",\"text\":\"meet me, at \\\"home\\\"\",\"name\":\"Asha\",\"key\":\"abc\",\"to\":\"Ravi\",\"bytes\":3"), now)!!
        for (secret in listOf("meet", "home", "Asha", "abc", "Ravi", "RMX3392-fff3")) assertFalse(secret, out.contains(secret))
        assertEquals(true, out.contains("\"bytes\":3"))
    }

    @Test
    fun `ids, addresses, keys and numbers are cut out of an error text`() {
        val causes = listOf(
            "no device AA:BB:CC:11:22:33", "node 1d9b32465229 gone", "key q83vEjRWeJq83vEjRWeJq83vEjRWeJq83vEjRWeJ=", "asha@example.org refused", "call +91 98765 43210",
        )
        for (cause in causes) {
            val out = TestLog.line(event(",\"cause\":\"$cause\""), now)!!
            for (secret in listOf("AA:BB", "1d9b32465229", "q83vEj", "asha", "98765")) assertFalse("$cause -> $out", out.contains(secret))
        }
        assertEquals("GATT connect failed after 4 attempts (last status -3)", TestLog.cleaned("GATT connect failed after 4 attempts (last status -3)"))
    }

    @Test
    fun `how far a message came and how often it went on can be read from it`() {
        val fields = ",\"kind\":\"message\",\"through_phones\":4,\"times\":2"
        assertEquals(true, TestLog.line(event(fields), now)!!.endsWith("\"ev\":\"x\"$fields}"))
    }

    @Test
    fun `a range test can be read from it`() {
        val fields = ",\"link\":\"ble-c-1\",\"phy\":\"LONG\",\"rssi\":-91,\"heard_ago_ms\":1200,\"sent\":9,\"arrived\":7,\"waiting\":2"
        assertEquals(true, TestLog.line(event(fields), now)!!.endsWith("\"ev\":\"x\"$fields}"))
        val change = ",\"switch\":\"long_range\",\"on\":true"
        assertEquals(true, TestLog.line(event(change), now)!!.contains(change))
    }

    @Test
    fun `it tells headphones from the loudspeaker, by a number only`() {
        val out = TestLog.line(event(",\"tone\":\"CHIME\",\"output\":8,\"device\":\"Asha's buds\""), now)!!
        assertEquals(true, out.endsWith("\"tone\":\"CHIME\",\"output\":8}"))
    }

    @Test
    fun `half a line, as a stopped app leaves it, is skipped`() {
        assertNull(TestLog.line("{\"t_ns\":5,\"wall_ms\":${now - hour},\"ev\":\"fra", now))
        assertNull(TestLog.line("", now))
        assertNull(TestLog.line("somebody wrote this", now))
    }
}
