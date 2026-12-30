package com.chmod777.itantra.transport

import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.rules.LinkPhy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * One-hop byte transport to one peer (spec §6). Nothing above this interface may
 * touch BluetoothGatt, BluetoothSocket, MAC addresses or other transport IDs.
 *
 * A "frame" is one complete link frame (see `protocol/LinkFrame`). Implementations
 * fragment and reassemble internally and only ever deliver complete frames.
 */
interface PeerLink {
    /** The peer's rotating advertised short ID for BLE; a random per-link ID otherwise. Not identity. */
    val peerSessionId: ByteArray
    /**
     * What this phone calls the other one. Normally its short ID. Short IDs are public and nobody has
     * to prove theirs, so a second phone that uses one already in use gets a name of its own.
     */
    val peerName: String get() = peerSessionId.toHex()

    /** Which device sent this, as far as the radio knows. Only for counting attempts: a short ID can be anybody's. */
    val sourceKey: String get() = peerName
    val state: State get() = stateFlow.value
    val stateFlow: StateFlow<State>

    /** INITIATOR = this side opened the link (GATT client); it also initiates Noise. */
    val role: LinkRole
    val transportKind: TransportKind

    /** Local-only label for logs and metrics. */
    val linkId: String

    /** Largest single frame this link accepts. */
    val maxFrameBytes: Int

    /** Negotiated ATT MTU for BLE GATT links; null for stream transports. For metrics only. */
    val negotiatedMtu: Int? get() = null

    suspend fun connect()

    /** Suspends until every fragment of [frame] is accepted by the radio stack, or throws [LinkClosedException]. */
    suspend fun send(frame: ByteArray)

    /** Complete inbound frames. Single collector. Completes when the link closes. */
    fun incomingFrames(): Flow<ByteArray>

    suspend fun close()

    /** Ends a connection on which only one direction may still work, and tells the other phone if that is possible. */
    suspend fun endUnanswered() = close()

    /** When anything last arrived, by [com.chmod777.itantra.dtn.DtnClock.elapsedMs]. Also a part of a frame. 0: not known. */
    val heardAtMs: Long get() = 0

    /**
     * The handshake proved that this link and [older] lead to the same phone. True: this one takes its place.
     * False: both phones called at the same moment, and the older one is the one that both of them keep.
     */
    fun replaces(older: PeerLink): Boolean = true

    /** The handshake is done: it is known who is on the other side. */
    fun greeted() = Unit

    /** How it sends now, as the radio reports it. */
    val phy: LinkPhy get() = LinkPhy.UNKNOWN

    /** Something is about to be sent, or there is an SOS here, so this connection should be fast now. Never waits. */
    fun hurry(sos: Boolean) = Unit

    /** What both phones said in the handshake. [both]: long range is switched on in each of them. */
    fun onLongRangeAgreed(both: Boolean) = Unit

    enum class State { IDLE, CONNECTING, READY, CLOSING, CLOSED, FAILED }
}

enum class LinkRole { INITIATOR, RESPONDER }

enum class TransportKind(val label: String) {
    BLE_GATT("BLE_GATT"),
    RFCOMM("RFCOMM"),
    IN_MEMORY_TEST("IN_MEMORY_TEST"),
}

open class LinkClosedException(message: String, cause: Throwable? = null) : Exception(message, cause)
