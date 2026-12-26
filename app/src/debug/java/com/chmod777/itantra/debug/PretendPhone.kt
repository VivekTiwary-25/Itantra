package com.chmod777.itantra.debug

import android.content.Context
import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.dtn.sqlite.NetDatabase
import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.session.NetworkingCore
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.sos.SosManager
import com.chmod777.itantra.sos.SosRadio
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.transport.LinkClosedException
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.PeerLink
import com.chmod777.itantra.transport.TransportKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * DEBUG BUILDS ONLY, for when just one real phone is at hand: a second "phone" inside this app. Only the radio is
 * pretended. The handshake, the encryption, the messages, the SOS and everything this phone does about them are real.
 * [stop] removes the contact and the messages it made, and nothing else.
 */
object PretendPhone {
    const val NAME = "Test phone"
    private const val FILE = "pretend_phone.db"

    private class Line(override val role: LinkRole, override val peerSessionId: ByteArray) : PeerLink {
        lateinit var other: Line
        private val inbound = Channel<ByteArray>(Channel.UNLIMITED)
        override val stateFlow = MutableStateFlow(PeerLink.State.READY)
        override val transportKind = TransportKind.IN_MEMORY_TEST
        override val linkId = "pretend-${role.name.lowercase()}"
        override val maxFrameBytes = ProtocolConfig.DEFAULT.maxLinkFrameBytes
        override suspend fun connect() = Unit
        override suspend fun send(frame: ByteArray) {
            if (state != PeerLink.State.READY || !other.inbound.trySend(frame.copyOf()).isSuccess) throw LinkClosedException("$linkId is closed")
        }
        override fun incomingFrames() = inbound.receiveAsFlow()
        override suspend fun close() {
            if (state == PeerLink.State.CLOSED) return
            stateFlow.value = PeerLink.State.CLOSED
            inbound.close()
            other.close()
        }
    }

    private class Phone(val scope: CoroutineScope, val database: NetDatabase, val identity: LocalIdentity, val dtn: DtnNode, val sos: SosManager)
    private var phone: Phone? = null

    fun start(context: Context) {
        stop(context)
        val config = ProtocolConfig.DEFAULT
        val radio = NetworkingRuntime.session.value ?: error("the radio is off")
        val clock = NetworkingRuntime.clock
        val scope = CoroutineScope(radio.scope.coroutineContext + SupervisorJob(radio.scope.coroutineContext[Job]))
        val identity = LocalIdentity.generate(NAME)
        val database = NetDatabase(context, config, FILE)
        val dtn = DtnNode(identity, database, database, clock, config)
        lateinit var core: NetworkingCore
        val sos = SosManager(
            scope, clock, config, MetricsSink.NONE,
            object : SosRadio by SosRadio.Silent { override fun sessions() = core.sessionHandles() },
        ).also { it.receiving = SosReceiving.OFF }
        core = NetworkingCore(
            scope, dtn, config, clock, MetricsSink.NONE, listOf(sos), NoiseStaticKey.generate(),
            PeerCapabilities(config.protocolMajor, PeerCapabilities.FLAG_DTN_RELAY or PeerCapabilities.flagsFor(SosReceiving.OFF)),
        )
        core.start()
        context.getSharedPreferences("pretend_phone", Context.MODE_PRIVATE).edit().putString("node", identity.nodeId.toHex()).commit()
        phone = Phone(scope, database, identity, dtn, sos)
        database.upsert(known(NetworkingRuntime.identity.value!!, "Me"))
        NetworkingRuntime.database.upsert(known(identity, NAME))
        val there = Line(LinkRole.INITIATOR, ByteArray(8) { 1 })
        val here = Line(LinkRole.RESPONDER, ByteArray(8) { 0x55 })
        there.other = here
        here.other = there
        radio.core.attach(here)
        core.attach(there)
    }

    fun say(text: String, language: String) {
        val it = phone ?: error("not started")
        it.dtn.createMessage(NetworkingRuntime.identity.value!!.nodeId, text, language)
    }

    fun askForHelp() = (phone ?: error("not started")).sos.startSos(null, "en")
    fun endSos() = (phone ?: error("not started")).sos.cancelSos()

    fun stop(context: Context) {
        val it = phone
        phone = null
        if (it != null) {
            it.scope.cancel()
            it.database.close()
            AlertCenter.onPersonGone(it.identity.nodeId.toHex())
        }
        val mine = NetworkingRuntime.database
        // Also what an earlier run left behind when the app was closed in between.
        mine.all().filter { c -> c.localName == NAME && c.nodeId.contentEquals(it?.identity?.nodeId ?: leftOver(context)) }.forEach { c ->
            mine.remove(c.nodeId)
            context.getSharedPreferences("alert_settings", Context.MODE_PRIVATE).edit().remove("contact:" + c.nodeId.toHex()).apply()
            mine.writableDatabase.delete("delivered", "hex(sender_node_id)=?", arrayOf(c.nodeId.toHex().uppercase()))
        }
        context.deleteDatabase(FILE)
        context.deleteSharedPreferences("pretend_phone")
    }

    /** Who the last pretend phone was, so that only what it made is ever removed. */
    private fun leftOver(context: Context): ByteArray? = context.getSharedPreferences("pretend_phone", Context.MODE_PRIVATE)
        .getString("node", null)?.let { hex -> ByteArray(hex.length / 2) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() } }

    private fun known(who: LocalIdentity, name: String) =
        TrustedContact.fromVerifiedCapsule(ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(who.signedCapsule())), name, System.currentTimeMillis())
}
