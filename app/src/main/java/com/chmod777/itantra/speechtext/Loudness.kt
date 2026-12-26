package com.chmod777.itantra.speechtext

import kotlin.math.abs

/** These voices come out at very different volumes, some of them hard to hear. Each sentence is raised to the same peak. */
object Loudness {
    private const val PEAK = 0.95f
    /** Below this there is no speech in it, only noise that nobody wants louder. */
    private const val SILENCE = 0.005f

    fun raise(samples: FloatArray): FloatArray {
        var highest = 0f
        for (s in samples) highest = maxOf(highest, abs(s))
        if (highest < SILENCE) return samples
        val gain = PEAK / highest
        return FloatArray(samples.size) { samples[it] * gain }
    }
}
