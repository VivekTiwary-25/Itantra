package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.people.BlockTags
import com.chmod777.itantra.protocol.ID_BYTES
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.session.SessionHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** What the SOS engine needs to know about blocks and passes. */
interface SosPeople {
    /** This phone's key for block tags, proven for one connection, or null when blocking is not in use. */
    fun keyFor(channel: ByteArray): BlockTags.Key?
    fun tagFor(receiver: ByteArray, signature: ByteArray, channel: ByteArray): ByteArray?
    /** Blocked for SOS, and not only for messages. */
    fun isBlocked(tagHex: String): Boolean
    /** The app at the other end showed a good pass. It says nothing about the person. */
    fun isRealApp(sessionKey: String): Boolean

    object None : SosPeople {
        override fun keyFor(channel: ByteArray): BlockTags.Key? = null
        override fun tagFor(receiver: ByteArray, signature: ByteArray, channel: ByteArray): ByteArray? = null
        override fun isBlocked(tagHex: String) = false
        override fun isRealApp(sessionKey: String) = false
    }
}

/** What both halves of the SOS engine share. Everything here is called while holding [lock]. */
internal class SosShared(
    val scope: CoroutineScope,
    val clock: DtnClock,
    val metrics: MetricsSink,
    val radio: SosRadio,
    val store: SosStore,
    val plan: PlanConfig,
    val people: SosPeople,
) {
    val lock = Any()
    val events = MutableSharedFlow<SosEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val outboxes = HashMap<String, Channel<ProtocolFrame>>()

    val now: Long get() = clock.elapsedMs()

    /** Always true while passes are not required. Never judges the person, only the app. */
    fun proven(key: String?): Boolean = !plan.passEnforcement || key != null && people.isRealApp(key)

    fun session(key: String?): SessionHandle? = key?.let { k -> radio.sessions().firstOrNull { it.peerSessionKey == k } }

    /**
     * Queues frames for one connection. They leave in the order they were posted, so a phone never
     * sees an older state after a newer one. False when there is no connection to that phone.
     */
    fun post(key: String?, vararg frames: ProtocolFrame): Boolean {
        if (session(key) == null) return false
        val box = outboxes.getOrPut(key!!) {
            Channel<ProtocolFrame>(MAX_QUEUED).also { channel ->
                scope.launch {
                    for (frame in channel) runCatching { session(key)?.sendFrame(frame) }
                        .onFailure { metrics.record("sos_send_failed", mapOf("frame" to frame.type.name)) }
                }
            }
        }
        if (frames.any { !box.trySend(it).isSuccess }) {
            // Leaving one out would show that phone a wrong state. A new connection starts from a clean one.
            session(key)?.let { slow -> scope.launch { slow.close() } }
            return false
        }
        return true
    }

    fun closeOutbox(key: String) {
        outboxes.remove(key)?.close()
    }

    companion object {
        private const val MAX_QUEUED = 2_000

        /**
         * An SOS is named after its own signing key, so nobody else can send, change or end
         * something under the same name.
         */
        fun idFor(publicKey: ByteArray): ByteArray = Primitives.sha256(Domains.SOS_ID, publicKey).copyOf(ID_BYTES)

        fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
