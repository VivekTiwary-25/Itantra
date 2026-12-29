package com.chmod777.itantra.crypto

import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.protocol.BundleFrame
import com.chmod777.itantra.protocol.Priority
import com.chmod777.itantra.protocol.PrivateBundleV1
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.RelayState
import com.chmod777.itantra.protocol.WantMode
import com.chmod777.itantra.transport.ble.FragmentCodec
import org.junit.Assert.assertEquals
import org.junit.Test

/** How big a message is in the air. A phone writes at most 512 bytes at once, and one piece is lost less often than three. */
class MessageStepsTest {
    private val now = ProtocolConfig.DEFAULT
    /** The steps of version 1.4 and older. */
    private val before = now.copy(paddingBucketsBytes = listOf(256, 1024, 4096, 16 * 1024, 24 * 1024))
    private val writer = LocalIdentity.generate("writer")
    private val reader = LocalIdentity.generate("reader")

    private fun contact(of: LocalIdentity) =
        TrustedContact.fromVerifiedCapsule(ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(of.signedCapsule())), of.toString(), 0)

    private fun message(text: String, config: ProtocolConfig, priority: Priority = Priority.NORMAL) =
        PrivateMessageCrypto(config).createMessage(writer, contact(reader), text, "en", priority, 1_800_000_000_000).bundle

    /** Bytes and pieces in the air. The longest way: the last hop, almost out of time. */
    private fun inTheAir(bundle: PrivateBundleV1, state: RelayState = RelayState(8, now.privateHopGuard, now.normalPrivateLifetimeMs - 1)): Pair<Int, Int> {
        val frame = BundleFrame(WantMode.RELAY, bundle.encodeImmutable(), state).encode()
        val pieces = FragmentCodec.fragment(ByteArray(frame.size + NOISE_TAG), 1, 0, MOST_BYTES_AT_ONCE, now)
        return pieces.sumOf { it.size } to pieces.size
    }

    @Test
    fun aShortMessageIsOnePiece() {
        for (state in listOf(RelayState(2, 0, 200), RelayState(8, now.privateHopGuard, now.normalPrivateLifetimeMs - 1))) {
            val table = listOf(11, 44, 95).associateWith { length -> listOf(before, now).map { inTheAir(message("x".repeat(length), it), state) } }
            table.forEach { (length, sizes) -> println("STEPS $length bytes of text, ${state.accumulatedAgeMs} ms old: before ${sizes[0]}, now ${sizes[1]}") }
            assertEquals(listOf(1, 3, 3), table.values.map { it[0].second })
            assertEquals(listOf(1, 1, 2), table.values.map { it[1].second })
        }
    }

    @Test
    fun theFirstStepIsTheLargestThatFitsInOnePieceEvenOnTheLongestWay() {
        fun pieces(step: Int) = Priority.entries.maxOf { inTheAir(message("x", now.copy(paddingBucketsBytes = listOf(step, 1024)), it)).second }
        val largest = (257..400).last { pieces(it) == 1 }
        assertEquals(largest, now.paddingBucketsBytes.first())
    }

    @Test
    fun noTextShowsItsLength() {
        val sizes = (1..300).map { message("x".repeat(it), now).ciphertext.size }.toSet()
        assertEquals(3, sizes.size)
    }

    @Test
    fun oldAndNewStepsCanBeReadByBoth() {
        for (length in listOf(1, 44, 95, 300, 700, 3_000, now.privateTextMaxBytes)) for ((from, to) in listOf(now to before, before to now)) {
            val bundle = PrivateBundleV1.decodeImmutable(message("x".repeat(length), from).encodeImmutable(), to)
            val opened = PrivateMessageCrypto(to).open(reader, contact(writer), bundle) as OpenedPayload.Message
            assertEquals(length, opened.message.text.length)
        }
    }

    private companion object {
        const val MOST_BYTES_AT_ONCE = 512
        const val NOISE_TAG = 16
    }
}
