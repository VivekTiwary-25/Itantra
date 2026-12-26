package com.chmod777.itantra

import com.chmod777.itantra.voice.SoundSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PcmRecorderTest {
    private val file = File.createTempFile("take", ".wav")
    @After fun away() { file.delete() }

    /** Like the Realme: a real clock, pure zeros for the first 160 ms, and sound that arrives 100 ms late. */
    private class SlowMicrophone(private val opens: Boolean = true, private val value: Short = 100) : SoundSource {
        var given = 0
        private var began = 0L
        @Volatile var closed = false
        override fun start(): Boolean { began = System.nanoTime(); return opens }
        override fun read(into: ShortArray, offset: Int, count: Int): Int {
            while ((System.nanoTime() - began) / 1_000_000 < LATE_MS + (given + count) / 16) Thread.sleep(1)
            for (i in 0 until count) into[offset + i] = if (given + i < 160 * 16) 0 else value
            given += count
            return count
        }
        override fun stop() { closed = true }
        companion object { const val LATE_MS = 100L }
    }

    private fun samples() = file.readBytes().drop(WAV_HEADER_SIZE).chunked(2) { (it[0].toInt() and 0xff) or (it[1].toInt() shl 8) }

    @Test
    fun `it is ready with the first real sound, not when the finger lands`() {
        val ready = CountDownLatch(1)
        val recorder = PcmRecorder(file) { SlowMicrophone() }
        val pressed = System.nanoTime()
        recorder.start(onReady = { ready.countDown() })
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        assertTrue("told to speak while the microphone still gave zeros", (System.nanoTime() - pressed) / 1_000_000 >= 160 + SlowMicrophone.LATE_MS)
        recorder.stop()
        recorder.await()
    }

    @Test
    fun `what was said just before letting go is in the file`() {
        val microphone = SlowMicrophone()
        val recorder = PcmRecorder(file) { microphone }
        val pressed = System.nanoTime()
        recorder.start(onReady = {})
        Thread.sleep(500)
        val heldMs = (System.nanoTime() - pressed) / 1_000_000
        recorder.stop()
        recorder.await()
        assertTrue("the last ${heldMs - samples().size / 16} ms are missing", samples().size / 16 >= heldMs)
        assertTrue(microphone.closed)
        assertEquals("the header knows the length", samples().size * 2, java.nio.ByteBuffer.wrap(file.readBytes(), 40, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
    }

    @Test
    fun `letting go does not hold up the screen, and a new take starts at once`() {
        val first = SlowMicrophone(value = 1)
        val sources = ArrayDeque(listOf(first, SlowMicrophone(value = 2)))
        var ends = 0
        val recorder = PcmRecorder(file) { sources.removeFirst() }
        recorder.start(onReady = {}, onEnd = { ends++ })
        Thread.sleep(300)
        val released = System.nanoTime()
        recorder.stop()
        assertTrue((System.nanoTime() - released) / 1_000_000 < 50)
        recorder.start(onReady = {}, onEnd = { ends++ })
        assertTrue("two microphones at once", first.closed)
        Thread.sleep(400)
        recorder.stop()
        recorder.await()
        assertEquals(setOf(0, 2), samples().toSet())
        assertEquals(2, ends)
    }

    @Test
    fun `a microphone that does not open leaves an empty file and says nothing`() {
        file.writeBytes(ByteArray(5_000))
        var ready = false
        var ended = false
        val recorder = PcmRecorder(file) { SlowMicrophone(opens = false) }
        recorder.start(onReady = { ready = true }, onEnd = { ended = true })
        recorder.await()
        assertEquals(0L, file.length())
        assertEquals(false, ready)
        assertTrue(ended)
    }
}
