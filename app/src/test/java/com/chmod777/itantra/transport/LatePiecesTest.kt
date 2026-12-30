package com.chmod777.itantra.transport

import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.protocol.LinkFrameType
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.testing.FakeClock
import com.chmod777.itantra.transport.ble.BleGattLinkCore
import com.chmod777.itantra.transport.ble.FragmentCodec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What arrives on a connection that has ended, and on those that only look like it. */
class LatePiecesTest {
    private val limits = ProtocolConfig.DEFAULT
    private val time = FakeClock()
    private val counts = ArrayList<Any?>()
    private val log = MetricsSink { event, fields -> if (event == "late_pieces") counts += fields["fragments"] }

    private inner class Link : BleGattLinkCore(LinkRole.RESPONDER, limits, time, log, ByteArray(LinkFrame.SHORT_ID_BYTES), null) {
        var duringWrite: () -> Unit = {}

        override suspend fun connect() {
            mutableState.value = PeerLink.State.CONNECTING
            completeHelloAndBecomeReady()
        }

        override fun startFragmentWrite(fragment: ByteArray): Boolean {
            duringWrite()
            onFragmentWriteComplete(true)
            return true
        }

        override fun askPhy(coded: Boolean) = Unit
        override fun readPhy() = Unit
        override fun releaseTransport() = Unit

        fun arrives(piece: ByteArray) = onFragmentReceived(piece)
        fun letGo() = onLetGo()
    }

    private var frames = 0
    private fun pieces(frame: ByteArray) = FragmentCodec.fragment(frame, 7, frames++, 20, limits)
    private val hello = LinkFrame.hello(ByteArray(LinkFrame.SHORT_ID_BYTES) { 5 }).encode()
    private val message = LinkFrame(LinkFrameType.NOISE_TRANSPORT, ByteArray(40) { it.toByte() }).encode()

    private suspend fun openLink() = Link().also { link ->
        pieces(hello).forEach(link::arrives)
        link.connect()
    }

    @Test
    fun `a link that is not open yet takes what comes`() = runBlocking {
        val link = Link()
        pieces(hello).forEach(link::arrives)
        pieces(message).forEach(link::arrives)
        link.connect()
        assertEquals(PeerLink.State.READY, link.state)
        assertArrayEquals(message, link.incomingFrames().first())
        assertTrue(counts.isEmpty())
    }

    @Test
    fun `a link that is saying goodbye still takes what comes`() = runBlocking {
        val link = openLink()
        val last = pieces(message)
        link.duringWrite = {
            link.duringWrite = {}
            last.forEach(link::arrives)
        }
        link.closeAndTell()
        assertEquals(PeerLink.State.CLOSED, link.state)
        val got = link.incomingFrames().toList()
        assertEquals(1, got.size)
        assertArrayEquals(message, got.single())
        assertTrue(counts.isEmpty())
    }

    @Test
    fun `pieces on a closed link are thrown away and only counted`() = runBlocking {
        val link = openLink()
        val heard = link.heardAtMs
        link.closeKeepingConnection()
        time.advance(1_000)
        repeat(3) { pieces(message).forEach(link::arrives) }
        assertTrue(link.incomingFrames().toList().isEmpty())
        assertEquals("the ended link is not alive because of them", heard, link.heardAtMs)
        val all = 3 * pieces(message).size
        assertEquals("one line, not one for each", listOf<Any?>(1), counts)

        time.advance(60_000)
        link.arrives(pieces(message).first())
        assertEquals(listOf<Any?>(1, all + 1), counts)

        link.arrives(pieces(message).first())
        link.letGo()
        link.letGo()
        assertEquals("the rest is noted once at the end", listOf<Any?>(1, all + 1, all + 2), counts)
    }

    @Test
    fun `without late pieces nothing is noted at the end`() = runBlocking {
        val link = openLink()
        link.closeKeepingConnection()
        link.letGo()
        assertTrue(counts.isEmpty())
    }
}
