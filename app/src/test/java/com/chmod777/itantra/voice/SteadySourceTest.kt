package com.chmod777.itantra.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SteadySourceTest {
    private var now = 0L
    private var starts = 0
    private var works = true
    private var broken = false
    private val microphone = object : SoundSource {
        override fun start(): Boolean = works.also { if (it) { starts++; broken = false } }
        override fun read(into: ShortArray, offset: Int, count: Int) = if (broken) -6 else count
        override fun stop() = Unit
    }
    private val steady = SteadySource({ now }, microphone).also { it.start() }
    private fun read() = steady.read(ShortArray(512), 0, 512)

    @Test
    fun `a recording that breaks off goes on`() {
        assertEquals(512, read())
        broken = true
        assertEquals("nothing heard, but not lost", 0, read())
        assertEquals(512, read())
        assertEquals(2, starts)
    }

    @Test
    fun `it is lost when another app has the microphone`() {
        broken = true
        works = false
        assertEquals(-6, read())
    }

    @Test
    fun `it is lost when it breaks again at once, not when it breaks much later`() {
        broken = true
        read()
        broken = true
        now = 500
        assertEquals(-6, read())
        now = 60_000
        assertEquals(0, read())
    }
}
