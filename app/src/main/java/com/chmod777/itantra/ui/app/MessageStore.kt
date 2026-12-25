package com.chmod777.itantra.ui.app

import com.chmod777.itantra.service.AlertCenter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.chmod777.itantra.crypto.shortHex
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.toMessageDeliveryState
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Logs, read straight from the DTN database.
 *
 * The database already holds both sides of every message, so nothing here is a copy that could
 * drift or be lost on a force-stop. The only thing kept outside it is the one fact the
 * database has no column for: which received messages have been opened.
 */
internal class MessageStore {
    /** Newest first. */
    var messages: List<UiMessage> by mutableStateOf(emptyList())
        private set

    val unreadCount: Int get() = messages.count { it.unread }

    init {
        refresh()
    }

    fun markRead(id: String) = AlertCenter.read.mark(listOf(id))

    /** Re-reads the database. */
    fun refresh() {
        val dtn = NetworkingRuntime.dtn
        val contacts = NetworkingRuntime.database.all().associateBy { it.nodeId.toHex() }
        fun nameOf(nodeId: ByteArray): String = contacts[nodeId.toHex()]?.localName ?: nodeId.shortHex()
        fun verified(nodeId: ByteArray): Boolean? = contacts[nodeId.toHex()]?.let { it.trustMethod == TrustMethod.QR_VERIFIED }

        val read = AlertCenter.read.ids.value

        val sent = dtn.outgoingMessages().map { out ->
            val id = out.bundleId.toHex()
            UiMessage(
                id = id,
                direction = Direction.OUTGOING,
                peer = nameOf(out.recipientNodeId),
                peerNodeIdHex = out.recipientNodeId.toHex(),
                peerVerified = verified(out.recipientNodeId),
                body = out.text,
                mode = MessageMode.NORMAL,
                timestamp = out.createdWallMs,
                unread = false,
                languageCode = out.language,
                delivery = out.state.toMessageDeliveryState(),
            )
        }
        val received = dtn.deliveredMessages().map { inc ->
            val id = inc.innerMessageId.toHex()
            UiMessage(
                id = id,
                direction = Direction.INCOMING,
                peer = nameOf(inc.senderNodeId),
                peerNodeIdHex = inc.senderNodeId.toHex(),
                peerVerified = verified(inc.senderNodeId),
                body = inc.text,
                mode = MessageMode.NORMAL,
                timestamp = inc.receivedWallMs,
                unread = id !in read,
                languageCode = inc.language,
                delivery = null,
            )
        }
        val merged = (sent + received).sortedByDescending { it.timestamp }
        if (merged != messages) messages = merged
    }

}

@Composable
internal fun rememberMessageStore(): MessageStore {
    val store = remember { MessageStore() }
    LaunchedEffect(store) {
        // The state-change flow covers every send and every relay hop. The events flow adds an
        // arrival and the store being swept; OutgoingStateChanged is left out of it because the
        // first flow already carries it.
        merge(
            ItantraNetwork.outgoingStateChanges.map { },
            NetworkingRuntime.dtn.events
                .filter { it is DtnEvent.MessageDelivered || it is DtnEvent.StoreChanged }
                .map { },
            AlertCenter.read.ids.map { },
        ).collect { store.refresh() }
    }
    return store
}
