package com.chmod777.itantra.debug

import android.os.SystemClock
import com.chmod777.itantra.voice.SoundSource
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** DEBUG BUILDS ONLY. Plays a 16 kHz mono WAV file into the app as if it were spoken now, then stays silent. */
internal class RecordingAsMicrophone(private val file: File) : SoundSource {
    private var samples = ShortArray(0)
    private var at = 0
    private var startedMs = 0L

    override fun start(): Boolean {
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.size > HEADER } ?: return false
        samples = ShortArray((bytes.size - HEADER) / 2).also { ByteBuffer.wrap(bytes, HEADER, bytes.size - HEADER).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        startedMs = SystemClock.elapsedRealtime()
        return true
    }

    override fun read(into: ShortArray, offset: Int, count: Int): Int {
        val wait = startedMs + (at + count) / 16 - SystemClock.elapsedRealtime()
        if (wait > 0) Thread.sleep(wait)
        for (i in 0 until count) into[offset + i] = samples.getOrElse(at + i) { 0 }
        at += count
        return count
    }

    override fun stop() = Unit

    private companion object { const val HEADER = 44 }
}
