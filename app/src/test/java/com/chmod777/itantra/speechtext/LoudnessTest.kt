package com.chmod777.itantra.speechtext

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class LoudnessTest {
    @Test fun aQuietSentenceIsRaised() = assertArrayEquals(floatArrayOf(0.475f, -0.95f, 0f), Loudness.raise(floatArrayOf(0.05f, -0.1f, 0f)), 1e-4f)
    @Test fun aSentenceThatIsTooLoudIsLowered() = assertArrayEquals(floatArrayOf(0.95f, -0.475f), Loudness.raise(floatArrayOf(1.9f, -0.95f)), 1e-4f)
    @Test fun silenceStaysSilence() = assertArrayEquals(floatArrayOf(0.001f, 0f), Loudness.raise(floatArrayOf(0.001f, 0f)), 0f)
}
