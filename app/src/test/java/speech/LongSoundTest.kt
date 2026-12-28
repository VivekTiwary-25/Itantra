package speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongSoundTest {
    private val rate = 16_000
    private fun sound(seconds: Int, quietAt: List<Double> = emptyList()) = FloatArray(seconds * rate) { i ->
        val t = i.toDouble() / rate
        if (quietAt.any { t >= it && t < it + 0.4 }) 0f else if (i % 2 == 0) 0.3f else -0.3f
    }

    private fun check(sound: FloatArray): List<IntRange> = LongSound.pieces(sound, rate).also { pieces ->
        assertEquals("nothing is lost and nothing is said twice", sound.indices.toList().size, pieces.sumOf { it.count() })
        assertEquals(0, pieces.first().first)
        assertEquals(sound.lastIndex, pieces.last().last)
        pieces.zipWithNext().forEach { (a, b) -> assertEquals(a.last + 1, b.first) }
        assertTrue("no piece is longer than the model takes", pieces.all { it.count() <= LongSound.LONGEST_S * rate })
    }

    @Test fun `an ordinary sentence stays whole`() = assertEquals(1, check(sound(12)).size)

    @Test fun `exactly the longest stays whole`() = assertEquals(1, check(sound(LongSound.LONGEST_S)).size)

    @Test fun `a long one is cut where it is quiet`() {
        val pieces = check(sound(100, quietAt = listOf(48.0, 90.0)))
        assertEquals(2, pieces.size)
        assertTrue("cut at ${pieces[0].last / rate.toDouble()} s", pieces[0].last / rate.toDouble() in 48.0..48.4)
    }

    @Test fun `without any quiet place it is cut all the same`() { assertTrue(check(sound(200)).size >= 4) }

    @Test fun `no crumb is left at the end`() = assertTrue(check(sound(61)).all { it.count() >= 5 * rate })

    @Test fun `no sound at all`() = assertEquals(emptyList<IntRange>(), LongSound.pieces(FloatArray(0), rate))
}
