package com.chmod777.itantra.network

import android.content.Context
import android.os.SystemClock
import com.chmod777.itantra.crypto.shortHex
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DeliveryState
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.NetworkingRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import speech.SpeechSetup

/** A trusted contact the product may address. Selection is by node ID, never by name. */
data class RecipientOption(val nodeIdHex: String, val name: String, /** Scanned face to face. */ val verified: Boolean)

/**
 * Product-level networking API (execution spec §8.2). The app shell talks only to
 * this object: no BluetoothGatt, sockets, MAC addresses, bundles or keys leak out.
 *
 * Speech stays outside: the app passes text + ISO language in and receives text +
 * language back, only for messages addressed to this phone.
 */
object ItantraNetwork {
    /** Safe to call from the activity, the service and every receiver. */
    fun init(context: Context) {
        NetworkingRuntime.init(context)
        AlertCenter.init(context)
        SpeechSetup.start(context)
    }

    val radioStatus: StateFlow<RadioStatus> get() = NetworkingRuntime.radioStatus

    /** Number of phones connected right now. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val nearbyLinkCount: Flow<Int>
        get() = NetworkingRuntime.session.flatMapLatest { session -> session?.core?.sessions?.map { it.size } ?: flowOf(0) }

    /** The one off switch. */
    fun setOn(on: Boolean) = NetworkingRuntime.setWanted(on)

    /** After a permission was given, or the app came back to the front. */
    fun refresh() = NetworkingRuntime.refreshRadio()

    fun recipients(): List<RecipientOption> =
        NetworkingRuntime.database.all().map { RecipientOption(it.nodeId.toHex(), it.localName, it.trustMethod == TrustMethod.QR_VERIFIED) }

    /**
     * Persists a signed, encrypted bundle for [recipientNodeIdHex] (spec §50). Returns
     * the bundle handle in state QUEUED, or a user-facing failure. Nothing is "sent" here.
     */
    fun queueTrustedMessage(recipientNodeIdHex: String, text: String, languageCode: String): Result<String> = runCatching {
        val nodeId = ByteArray(recipientNodeIdHex.length / 2) { recipientNodeIdHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val outgoing = NetworkingRuntime.dtn.createMessage(nodeId, text, languageCode)
        NetworkingRuntime.metrics.record(
            "product_queued",
            mapOf("bundle" to outgoing.bundleId.shortHex(), "lang" to languageCode, "t_queued_ns" to SystemClock.elapsedRealtimeNanos()),
        )
        outgoing.bundleId.toHex()
    }

    /** Sender state changes: QUEUED → RELAYED → DELIVERED (verified receipt only) / EXPIRED / UNKNOWN. */
    val outgoingStateChanges: Flow<Pair<String, DeliveryState>>
        get() = NetworkingRuntime.dtn.events.filterIsInstance<DtnEvent.OutgoingStateChanged>().map { it.message.bundleId.toHex() to it.message.state }

    fun currentStates(): Map<String, DeliveryState> = NetworkingRuntime.dtn.outgoingMessages().associate { it.bundleId.toHex() to it.state }

    /**
     * Timing hook for the later end-to-end benchmark (execution spec §9 Product test B).
     * Each value is this phone's monotonic clock only; cross-phone subtraction is invalid.
     */
    fun recordProductTiming(event: String, fields: Map<String, Any?> = emptyMap()) {
        NetworkingRuntime.metrics.record(event, fields + ("t_event_ns" to SystemClock.elapsedRealtimeNanos()))
    }
}
