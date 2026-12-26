package com.chmod777.itantra.rules

import com.chmod777.itantra.rules.SosReceiving.FIRST_RESPONDER
import com.chmod777.itantra.rules.SosReceiving.NORMAL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** With pass enforcement on: SOS from apps that showed no pass. */
class UnprovenSosTest {
    private val rules = SosAlertRules(PlanConfig.DEFAULT)
    private var next = 0
    private fun sos(t: Int, mode: SosReceiving = FIRST_RESPONDER, proven: Boolean = false, helping: Boolean = false) =
        rules.onSos("s$next", "p${next++}", mode, helping, t * 1_000L, proven)

    @Test
    fun `however many there are, a first responder hears one alarm every ten minutes`() {
        val rings = (0..1_900).filter { t ->
            val now = if (t % 7 == 0) sos(t) else SosSound.SILENT
            now == SosSound.ALARM || rules.tick(t * 1_000L) == SosSound.ALARM
        }
        assertEquals(listOf(0, 600, 1_200, 1_800), rings)
    }

    @Test
    fun `one that was seen does not ring again`() {
        assertEquals(SosSound.ALARM, sos(0))
        assertEquals(SosSound.SILENT, sos(5))
        rules.onSeen()
        assertTrue((6..1_300).none { rules.tick(it * 1_000L) != SosSound.SILENT })
    }

    @Test
    fun `they never keep a proven one quiet for longer than the usual minute`() {
        assertEquals(SosSound.ALARM, sos(0))
        assertEquals(SosSound.SILENT, sos(10, proven = true))
        assertEquals(SosSound.ALARM, rules.tick(60_000))
        assertEquals("and that alarm repeats as always", SosSound.ALARM, rules.tick(120_000))
    }

    @Test
    fun `a normal phone makes one ordinary sound for them in ten minutes, and proven ones still have their own`() {
        assertEquals(SosSound.NOTIFICATION, sos(0, NORMAL))
        assertEquals(SosSound.SILENT, sos(120, NORMAL))
        assertEquals(SosSound.NOTIFICATION, sos(180, NORMAL, proven = true))
        assertEquals(SosSound.NOTIFICATION, sos(600, NORMAL))
    }

    @Test
    fun `unproven ones cannot use up a normal phone's sounds`() {
        (0..1_800 step 30).forEach { sos(it, NORMAL) }
        assertEquals(SosSound.NOTIFICATION, sos(1_860, NORMAL, proven = true))
    }

    @Test
    fun `after ten the rest fold into one line, and proven ones never fold`() {
        val list = List(40) { it to (it % 2 == 0) } // Every second one is proven.
        val (shown, folded) = foldUnproven(list, 10) { it.second }
        assertEquals(20 + 10, shown.size)
        assertEquals(10, folded)
        assertEquals("the order stays", shown.sortedBy { it.first }, shown)
    }
}
