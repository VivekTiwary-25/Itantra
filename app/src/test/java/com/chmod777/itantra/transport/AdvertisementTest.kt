package com.chmod777.itantra.transport

import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.transport.ble.AdvertisementPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertisementTest {
    private val id = ByteArray(8) { it.toByte() }

    @Test
    fun `everything fits in the ten bytes there is room for and comes back the same`() {
        for (receiving in SosReceiving.entries) for (open in listOf(true, false)) for (help in HelpState.entries) for (minutes in listOf(0L, 4L, 20L, 600L)) {
            val payload = AdvertisementPayload.of(id, receiving, open, help, minutes * 60_000)
            val bytes = payload.encode()
            assertEquals(10, bytes.size)
            val back = AdvertisementPayload.parse(bytes)!!
            assertEquals(receiving, back.receiving)
            assertEquals(open, back.sosActive)
            if (open) assertEquals(help, back.help)
            assertEquals(payload, back)
        }
    }

    @Test
    fun `waiting time is sent as a rough step that never says too much`() {
        fun waited(ms: Long) = AdvertisementPayload.of(id, SosReceiving.NORMAL, true, HelpState.NOBODY, ms).waitedAtLeastMs
        assertEquals(listOf(0L, 60_000L, 180_000L, 3_600_000L), listOf(59_000L, 60_000L, 200_000L, 9_000_000L).map(::waited))
    }

    @Test
    fun `an old or damaged signal is ignored`() {
        val good = AdvertisementPayload.of(id, SosReceiving.NORMAL, false, HelpState.NOBODY, 0).encode()
        assertNull(AdvertisementPayload.parse(good.copyOf(9)))
        assertNull(AdvertisementPayload.parse(good.also { it[0] = 1 }))
        assertNull(AdvertisementPayload.parse(null))
    }
}
