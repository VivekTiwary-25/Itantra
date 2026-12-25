package com.chmod777.itantra.protocol

import com.chmod777.itantra.protocol.cbor.CborCodec
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.protocol.cbor.cborMap
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.protocol.cbor.Cbor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ProtocolFramesTest {
    private val config = ProtocolConfig.DEFAULT
    private val id = ByteArray(16) { it.toByte() }
    private val hash = ByteArray(32) { 9 }

    private fun roundTrip(frame: ProtocolFrame): ProtocolFrame {
        val decoded = ProtocolFrame.decode(frame.encode(), config)
        assertEquals(frame.type, decoded.type)
        assertTrue(frame.encode().contentEquals(decoded.encode()))
        return decoded
    }

    @Test
    fun everyFrameTypeRoundTrips() {
        val summary = BundleSummary(id, hash, id, BundleKind.PRIVATE, Priority.URGENT, 1_000, 300, 4)
        val frames = listOf(
            InventoryFrame(7, 0, listOf(summary)),
            InventoryEndFrame(7, 1),
            WantFrame(7, listOf(WantEntry(id, hash, WantMode.DESTINATION))),
            BundleFrame(WantMode.RELAY, ByteArray(40), RelayState(2, 1, 5_000)),
            BundleAckFrame(id, hash, AckStatus.PERSISTED),
            TombstoneFrame(ByteArray(80)),
            SosOfferFrame(id, 1, "kn", 10, ByteArray(32), ByteArray(64)),
            SosAcceptFrame(id, ByteArray(32) { 4 }),
            SosResumeFrame(id, ByteArray(32) { 5 }),
            SosWordsFrame(id, 2, "kn", SosCategory.MEDICAL, "ಸಹಾಯ"),
            SosStateFrame(id, HelpState.COMING),
            SosSyncFrame(id, 12),
            SosChatFrame(id, 3, "hi", "नमस्ते"),
            SosCancelFrame(id, ByteArray(64)),
            SosCodeFrame(id, SosCodeFrame.Step.COMMIT, ByteArray(32) { 7 }),
            ProbeFrame(ByteArray(8), 1, 0, true, ByteArray(100)),
            ProbeEchoFrame(ByteArray(8), 2, listOf(123L, 456L), ByteArray(0)),
            BlockKeyFrame(FrameType.SOS_BLOCK_KEY, id, ByteArray(32), ByteArray(64)),
            BlockKeyFrame(FrameType.PERSON_BLOCK_KEY, null, ByteArray(32), ByteArray(64)),
            SosBlockTagFrame(id, ByteArray(16) { 8 }),
            PersonBlockTagFrame(ByteArray(16) { 8 }),
            AppPassFrame(ByteArray(157), ByteArray(72)),
            PersonSimpleFrame(FrameType.PERSON_BLOCK_KEY_ASK),
            PersonCodeFrame(FrameType.PERSON_CODE_ASK, ByteArray(8)),
            PersonCodeFrame(FrameType.PERSON_CODE_SHOWN, ByteArray(8), ByteArray(64)),
            PersonCodeFrame(FrameType.PERSON_CODE_REFUSED, ByteArray(8), ByteArray(32)),
            PersonCodeFrame(FrameType.PERSON_CODE_DONE, ByteArray(8), ByteArray(32)),
            PersonCardFrame(PersonCardFrame.Purpose.SCANNED, ByteArray(8), ByteArray(200), ByteArray(64), ByteArray(32), ByteArray(0)),
            PersonCardFrame(PersonCardFrame.Purpose.ASK, ByteArray(0), ByteArray(200), ByteArray(64), ByteArray(0), ByteArray(16)),
            PersonNearbyFrame(true, "आशा"),
        ) + listOf(FrameType.SOS_DECLINE, FrameType.SOS_CONFIRM, FrameType.SOS_END, FrameType.SOS_GOING, FrameType.SOS_ARRIVED)
            .map { SosSimpleFrame(it, id) }
        frames.forEach { roundTrip(it) }
        assertEquals(FrameType.entries.toSet(), frames.map { it.type }.toSet())
    }

    @Test
    fun rejectsUnknownTypesExtraFieldsAndOversizedCollections() {
        assertThrows(MalformedInputException::class.java) { ProtocolFrame.decode(CborCodec.encode(cborMap { put(0, 99) }), config) }
        val withExtra = CborCodec.encode(cborMap { put(0, FrameType.SOS_END.wire); put(1, id); put(2, 1) })
        assertThrows(MalformedInputException::class.java) { ProtocolFrame.decode(withExtra, config) }
        val summaries = List(config.inventoryPageSize + 1) { BundleSummary(id, hash, id, BundleKind.PRIVATE, Priority.NORMAL, 1, 1, 1) }
        assertThrows(MalformedInputException::class.java) { ProtocolFrame.decode(InventoryFrame(1, 0, summaries).encode(), config) }
        val badId = CborCodec.encode(cborMap { put(0, FrameType.SOS_END.wire); put(1, ByteArray(15)) })
        assertThrows(MalformedInputException::class.java) { ProtocolFrame.decode(badId, config) }
        // Excess nesting inside a frame.
        var deep: Cbor = Cbor.UInt(1)
        repeat(6) { deep = Cbor.Arr(listOf(deep)) }
        val nested = CborCodec.encode(cborMap { put(0, FrameType.WANT.wire); put(1, 1); put(2, deep) })
        assertThrows(MalformedInputException::class.java) { ProtocolFrame.decode(nested, config) }
        // Garbage bytes.
        repeat(200) { seed ->
            val junk = Random(seed).nextBytes(Random(seed).nextInt(1, 64))
            runCatching { ProtocolFrame.decode(junk, config) }.exceptionOrNull()?.let { assertTrue(it is MalformedInputException) }
        }
    }
}
