package com.chmod777.itantra.transport.ble

import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import java.util.UUID

/**
 * Legacy-advertising-sized service data (audit #7): `version(1) | state(1) | short_id(8)`.
 *
 * On air: flags AD (3 B) + service-data-128 AD (1 len + 1 type + 16 UUID + 10 data = 28 B)
 * = 31 B. No device name, TX power, user name, key or fingerprint is advertised.
 */
data class AdvertisementPayload(val state: Int, val shortId: ByteArray) {
    val sosActive: Boolean get() = state and SOS != 0
    val receiving: SosReceiving
        get() = when {
            state and FIRST_RESPONDER != 0 -> SosReceiving.FIRST_RESPONDER
            state and CAN_BE_ASKED != 0 -> SosReceiving.NORMAL
            else -> SosReceiving.OFF
        }
    /** Meaningful only with [sosActive]. A hint like everything here: anyone can send anything. */
    val help: HelpState get() = HelpState.entries[state shr HELP_SHIFT and 3]
    val waitedAtLeastMs: Long get() = WAITED_MINUTES[state shr WAITED_SHIFT and 7] * 60_000L

    fun encode(): ByteArray = byteArrayOf(VERSION.toByte(), state.toByte()) + shortId

    override fun equals(other: Any?): Boolean = other is AdvertisementPayload && state == other.state && shortId.contentEquals(other.shortId)
    override fun hashCode(): Int = shortId.contentHashCode()

    companion object {
        const val VERSION = 2
        const val ENCODED_BYTES = 2 + LinkFrame.SHORT_ID_BYTES
        private const val SOS = 0x01
        private const val CAN_BE_ASKED = 0x02
        private const val FIRST_RESPONDER = 0x04
        private const val HELP_SHIFT = 3
        private const val WAITED_SHIFT = 5
        private val WAITED_MINUTES = intArrayOf(0, 1, 3, 6, 9, 15, 30, 60)

        fun of(shortId: ByteArray, receiving: SosReceiving, sosOpen: Boolean, help: HelpState, waitedMs: Long): AdvertisementPayload {
            var state = when (receiving) {
                SosReceiving.OFF -> 0
                SosReceiving.NORMAL -> CAN_BE_ASKED
                SosReceiving.FIRST_RESPONDER -> CAN_BE_ASKED or FIRST_RESPONDER
            }
            if (sosOpen) {
                val step = WAITED_MINUTES.indexOfLast { waitedMs >= it * 60_000L }.coerceAtLeast(0)
                state = state or SOS or (help.ordinal shl HELP_SHIFT) or (step shl WAITED_SHIFT)
            }
            return AdvertisementPayload(state, shortId)
        }

        /** Returns null for anything that is not a well-formed signal of this version. */
        fun parse(serviceData: ByteArray?): AdvertisementPayload? {
            if (serviceData == null || serviceData.size != ENCODED_BYTES || serviceData[0].toInt() != VERSION) return null
            return AdvertisementPayload(serviceData[1].toInt() and 0xFF, serviceData.copyOfRange(2, ENCODED_BYTES))
        }
    }
}

/** The single custom iTantra GATT service (spec §7). UUIDs are fixed protocol constants. */
object GattProfile {
    val SERVICE_UUID: UUID = UUID.fromString("7a1c0001-5e7d-4c9b-9f2a-1a7a47a10001")
    val CLIENT_TO_SERVER_UUID: UUID = UUID.fromString("7a1c0002-5e7d-4c9b-9f2a-1a7a47a10001")
    val SERVER_TO_CLIENT_UUID: UUID = UUID.fromString("7a1c0003-5e7d-4c9b-9f2a-1a7a47a10001")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** ATT header overhead for a write/indication value. */
    const val ATT_OVERHEAD = 3
    const val DEFAULT_ATT_MTU = 23

    /**
     * Largest attribute value Android accepts (Core spec GATT maximum). On API 33+
     * `writeCharacteristic` / `notifyCharacteristicChanged` throw for longer values,
     * so an MTU of 517 still allows only 512-byte fragments (found on real phones).
     */
    const val MAX_ATTRIBUTE_VALUE = 512

    /** Bytes available for one fragment (header + payload) at a negotiated ATT MTU. */
    fun fragmentBudget(attMtu: Int): Int = minOf(attMtu - ATT_OVERHEAD, MAX_ATTRIBUTE_VALUE)
}
