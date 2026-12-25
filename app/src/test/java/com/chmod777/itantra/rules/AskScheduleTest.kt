package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AskScheduleTest {
    private val schedule = AskSchedule(PlanConfig.DEFAULT)
    private fun normal(i: Int, dbm: Int = -60 - i) = AskCandidate("n$i", SosReceiving.NORMAL, false, dbm)
    private fun responder(i: Int) = AskCandidate("r$i", SosReceiving.FIRST_RESPONDER, false, -90)

    /** Runs second by second and returns how many normal phones had been asked by each time. */
    private fun run(seconds: Int, range: (Int) -> List<AskCandidate>): Map<Int, List<String>> {
        val asked = LinkedHashSet<String>()
        var normals = 0
        return (0..seconds).associateWith { t ->
            val now = schedule.next(t * 1_000L, range(t), asked, normals)
            now.forEach { assertTrue("${it.key} asked twice", asked.add(it.key)) }
            normals += now.count { it.receiving == SosReceiving.NORMAL }
            now.map { it.key }
        }
    }

    @Test
    fun `at once every first responder and the three nearest normal phones`() {
        val first = run(0) { List(4) { i -> responder(i) } + listOf(normal(9), normal(1), normal(5), normal(2)) }.getValue(0)
        assertEquals(setOf("r0", "r1", "r2", "r3", "n1", "n2", "n5"), first.toSet())
    }

    @Test
    fun `eight normal phones at ten seconds, then five more at forty and every thirty`() {
        val asked = run(100) { List(60) { i -> normal(i) } }
        fun by(t: Int) = asked.filterKeys { it <= t }.values.sumOf { it.size }
        assertEquals(listOf(3, 3, 8, 8, 13, 13, 18, 23), listOf(0, 9, 10, 39, 40, 69, 70, 100).map(::by))
    }

    @Test
    fun `phones that are off or have their own SOS are never asked`() {
        val range = listOf(AskCandidate("off", SosReceiving.OFF, false, -40), AskCandidate("own", SosReceiving.FIRST_RESPONDER, true, -40), normal(1))
        assertEquals(listOf("n1"), run(200) { range }.values.flatten())
    }

    @Test
    fun `someone who walks in later is asked, and asking stops after fifteen minutes`() {
        val asked = run(950) { t -> listOf(normal(1)) + (if (t >= 300) listOf(normal(2)) else emptyList()) + (if (t >= 900) listOf(responder(1)) else emptyList()) }
        assertEquals(listOf("n2"), asked.getValue(300))
        assertTrue(asked.values.flatten().none { it == "r1" })
    }
}
