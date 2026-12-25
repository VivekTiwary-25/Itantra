package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class SosListOrderTest {
    private val order = SosListOrder(PlanConfig.DEFAULT)
    private val minute = 60_000L
    private fun item(id: String, help: HelpState = HelpState.NOBODY, signal: SignalBand? = SignalBand.STRONG, waited: Long = 0, coming: Long = 0) =
        SosListItem(id, help, coming, signal, waited)
    private fun sorted(vararg items: SosListItem) = order.sort(items.toList()).map { it.id }

    @Test
    fun `nobody helping, then lost or slow helpers, then coming, then there`() {
        assertEquals(
            listOf("alone", "slow", "lost", "coming", "there"),
            sorted(
                item("there", HelpState.HERE, waited = 9 * minute), item("coming", HelpState.COMING, coming = 4 * minute, waited = 8 * minute),
                item("lost", HelpState.OUT_OF_CONTACT, waited = 6 * minute), item("slow", HelpState.COMING, coming = 5 * minute, waited = 7 * minute),
                item("alone", signal = SignalBand.WEAK),
            ),
        )
    }

    @Test
    fun `stronger signal first, and every three minutes moves a person up a band`() {
        assertEquals(listOf("s", "m", "w"), sorted(item("w", signal = SignalBand.WEAK), item("m", signal = SignalBand.MEDIUM), item("s")))
        assertEquals(listOf("w", "m"), sorted(item("m", signal = SignalBand.MEDIUM, waited = minute), item("w", signal = SignalBand.WEAK, waited = 3 * minute)))
    }

    @Test
    fun `far away for ten minutes comes before someone close who just asked`() {
        assertEquals(listOf("far", "near"), sorted(item("near"), item("far", signal = SignalBand.WEAK, waited = 10 * minute)))
    }

    @Test
    fun `a phone that cannot be heard counts as weak and is not lost`() {
        assertEquals(listOf("near", "unheard"), sorted(item("unheard", signal = null, waited = minute), item("near")))
    }
}
