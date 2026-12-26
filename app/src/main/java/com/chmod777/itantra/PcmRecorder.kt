package com.chmod777.itantra

import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.voice.SoundSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

// Lane 1 contract (docs/CONTRACTS.md): one WAV per utterance, 16 kHz, 16-bit, mono, PCM.
// The ASR models are trained on exactly this and silently produce garbage on anything else.
internal const val SAMPLE_RATE_HZ = 16000
internal const val WAV_HEADER_SIZE = 44

/**
 * One take while the button is held. A phone needs a moment before the microphone gives real sound:
 * until then it hands over pure zeros. [start] therefore says when it is really recording, and only
 * then may the phone tell the user to speak. After [stop] it goes on for a moment, because the last
 * sound of the last word is still on its way.
 */
internal class PcmRecorder(
    private val outputFile: File,
    private val config: PlanConfig = PlanConfig.DEFAULT,
    private val newSource: () -> SoundSource,
) {
    private class Take {
        /** When to stop, in nanoseconds of this process. */
        @Volatile var until: Long? = null
        lateinit var thread: Thread
    }

    private var take: Take? = null

    /** [onReady] and [onEnd] come from the recorder's own thread. [onReady] is left out when the microphone gives nothing. */
    fun start(onReady: () -> Unit, onEnd: () -> Unit = {}) {
        // A take that is only waiting for its last sound makes room at once.
        take?.let { it.until = System.nanoTime(); it.thread.join() }
        val next = Take()
        next.thread = Thread({ record(next, onReady, onEnd) }, "itantra-hold")
        take = next
        next.thread.start()
    }

    /** Returns at once. [await] waits for the end. */
    fun stop() {
        take?.let { if (it.until == null) it.until = System.nanoTime() + config.holdTailMs * 1_000_000 }
    }

    /** Blocks until the file is complete. */
    fun await() { take?.thread?.join() }

    private fun record(take: Take, onReady: () -> Unit, onEnd: () -> Unit) {
        val source = newSource()
        try {
            RandomAccessFile(outputFile, "rw").use { file ->
                file.setLength(0)
                if (!source.start()) return
                file.seek(WAV_HEADER_SIZE.toLong())
                val samples = ShortArray(SAMPLE_RATE_HZ / 50)
                val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                var ready = false
                while (take.until.let { it == null || System.nanoTime() - it < 0 }) {
                    val read = source.read(samples, 0, samples.size)
                    if (read < 0) break
                    if (!ready && (0 until read).any { samples[it].toInt() != 0 }) {
                        ready = true
                        onReady()
                    }
                    bytes.clear()
                    bytes.asShortBuffer().put(samples, 0, read)
                    file.write(bytes.array(), 0, read * 2)
                }
                val dataLength = file.length() - WAV_HEADER_SIZE
                file.seek(0)
                file.write(buildWavHeader(dataLength.coerceAtLeast(0)))
            }
        } finally {
            source.stop()
            onEnd()
        }
    }
}

internal fun buildWavHeader(dataLength: Long): ByteArray {
    val bitsPerSample = 16
    val channels = 1
    val byteRate = SAMPLE_RATE_HZ * channels * bitsPerSample / 8
    val blockAlign = channels * bitsPerSample / 8
    val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
    buffer.putInt((36 + dataLength).toInt())
    buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
    buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
    buffer.putInt(16)
    buffer.putShort(1.toShort()) // PCM
    buffer.putShort(channels.toShort())
    buffer.putInt(SAMPLE_RATE_HZ)
    buffer.putInt(byteRate)
    buffer.putShort(blockAlign.toShort())
    buffer.putShort(bitsPerSample.toShort())
    buffer.put("data".toByteArray(Charsets.US_ASCII))
    buffer.putInt(dataLength.toInt())
    return buffer.array()
}
