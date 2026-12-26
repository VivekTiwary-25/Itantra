package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmVolumeTest {
    private class Phone(override val max: Int, override var level: Int) : AlarmVolume.Knob
    private class Saved : AlarmVolume.Memory {
        var raised: AlarmVolume.Raised? = null
        override fun load() = raised
        override fun save(raised: AlarmVolume.Raised?) { this.raised = raised }
    }

    private val saved = Saved()

    @Test
    fun `a first responder's alarm is as loud as the phone can, and the old volume comes back`() {
        for (max in listOf(7, 15, 16, 25)) for (before in 0..max) {
            val phone = Phone(max, before)
            val volume = AlarmVolume(phone, saved)
            volume.raise(Tone.ALARM)
            assertEquals(max, phone.level)
            volume.putBack()
            assertEquals(before, phone.level)
        }
    }

    @Test
    fun `a priority person rings at 80 percent, and the old volume comes back`() {
        val phone = Phone(max = 15, level = 3)
        val volume = AlarmVolume(phone, saved)
        volume.raise(Tone.PRIORITY)
        assertEquals(12, phone.level)
        volume.putBack()
        assertEquals(3, phone.level)
    }

    @Test
    fun `it never makes a loud phone quieter`() {
        val phone = Phone(max = 15, level = 15)
        AlarmVolume(phone, saved).run { raise(Tone.PRIORITY); assertEquals(15, phone.level); putBack() }
        assertEquals(15, phone.level)
    }

    @Test
    fun `a responder's alarm over a priority ring still ends at the user's own volume`() {
        val phone = Phone(max = 15, level = 2)
        val volume = AlarmVolume(phone, saved)
        volume.raise(Tone.PRIORITY)
        volume.raise(Tone.ALARM)
        assertEquals(15, phone.level)
        volume.putBack()
        assertEquals(2, phone.level)
    }

    @Test
    fun `after a crash while ringing, the next start puts it back`() {
        val phone = Phone(max = 15, level = 4)
        AlarmVolume(phone, saved).raise(Tone.ALARM)
        AlarmVolume(phone, saved).putBack()
        assertEquals(4, phone.level)
    }

    @Test
    fun `what the user sets while it rings is kept`() {
        val phone = Phone(max = 15, level = 4)
        val volume = AlarmVolume(phone, saved)
        volume.raise(Tone.ALARM)
        phone.level = 6
        volume.putBack()
        assertEquals(6, phone.level)
    }

    @Test
    fun `other sounds leave the volume alone`() {
        val phone = Phone(max = 15, level = 4)
        for (tone in listOf(Tone.RING, Tone.CHIME, Tone.SPEECH)) AlarmVolume(phone, saved).raise(tone)
        assertEquals(4, phone.level)
    }
}
