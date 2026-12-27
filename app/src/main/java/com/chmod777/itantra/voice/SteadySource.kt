package com.chmod777.itantra.voice

/**
 * A recording can break off when headphones connect or disconnect. It is opened again at once, and only
 * when that does not work, or it breaks again straight away, the microphone counts as lost.
 */
internal class SteadySource(private val nowMs: () -> Long, private val source: SoundSource) : SoundSource {
    private var lastBreakMs = Long.MIN_VALUE / 2

    override fun start() = source.start()

    override fun read(into: ShortArray, offset: Int, count: Int): Int {
        val read = source.read(into, offset, count)
        if (read >= 0) return read
        val now = nowMs()
        if (now - lastBreakMs < AGAIN_AFTER_MS) return read
        lastBreakMs = now
        source.stop()
        return if (source.start()) 0 else read
    }

    override fun stop() = source.stop()

    private companion object { const val AGAIN_AFTER_MS = 2_000L }
}
