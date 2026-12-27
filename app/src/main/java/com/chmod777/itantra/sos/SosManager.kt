package com.chmod777.itantra.sos

import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.BlockKeyFrame
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosAcceptFrame
import com.chmod777.itantra.protocol.SosBlockTagFrame
import com.chmod777.itantra.protocol.SosCancelFrame
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.protocol.SosChatFrame
import com.chmod777.itantra.protocol.SosCodeFrame
import com.chmod777.itantra.protocol.SosOfferFrame
import com.chmod777.itantra.protocol.SosResumeFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.protocol.SosStateFrame
import com.chmod777.itantra.protocol.SosSyncFrame
import com.chmod777.itantra.protocol.SosWordsFrame
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.SessionFeature
import com.chmod777.itantra.session.SessionHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * SOS between phones that are directly in range. It never hops.
 *
 * It belongs to the app and not to a Bluetooth session: switching Bluetooth off, or restarting the
 * phone, ends nobody's SOS. Only the person who sent one can end it.
 */
class SosManager(
    private val scope: CoroutineScope,
    clock: DtnClock,
    config: ProtocolConfig,
    metrics: MetricsSink,
    radio: SosRadio,
    store: SosStore = SosStore.None,
    plan: PlanConfig = PlanConfig.DEFAULT,
    people: SosPeople = SosPeople.None,
) : SessionFeature {
    override val frameTypes = setOf(
        FrameType.SOS_OFFER, FrameType.SOS_ACCEPT, FrameType.SOS_DECLINE, FrameType.SOS_CONFIRM, FrameType.SOS_CHAT,
        FrameType.SOS_END, FrameType.SOS_CANCEL, FrameType.SOS_GOING, FrameType.SOS_ARRIVED, FrameType.SOS_CODE,
        FrameType.SOS_WORDS, FrameType.SOS_STATE, FrameType.SOS_SYNC, FrameType.SOS_RESUME,
        FrameType.SOS_BLOCK_KEY, FrameType.SOS_BLOCK_TAG,
    )

    /** What the user chose for other people's SOS. */
    @Volatile var receiving: SosReceiving = SosReceiving.NORMAL

    private val s = SosShared(scope, clock, metrics, radio, store, plan, people)
    private val asker = AskerSide(s)
    /** Someone who needs help themselves is not asked. The other phone may not know that yet. */
    private val helper = HelperSide(s, config) { if (asker.isOpen) SosReceiving.OFF else receiving }
    private var ticker: Job? = null
    /** The connections Bluetooth was last told never to end. */
    private var kept = emptySet<String>()

    /** This phone's own SOS, or null. */
    val outgoing: StateFlow<OutgoingSosState?> = asker.state
    /** Other people's SOS, already in the order a helper should see them. Finished ones come last. */
    val incomingOffers: StateFlow<List<IncomingSos>> = helper.state
    /** What to put in the Bluetooth signal. */
    val signal: StateFlow<SosSignal> = asker.signal
    val events: SharedFlow<SosEvent> = s.events
    val helpingSomeone: Boolean get() = locked { helper.helpingSomeone }

    init {
        locked {
            val saved = store.load()
            asker.restore(saved)
            helper.restore(saved)
        }
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(s.lock) {
        try {
            block()
        } finally {
            keepTime()
            // At once: in a crowd Bluetooth makes room all the time, and must not end the connection to a new helper.
            val keep = asker.keeps() + helper.keeps()
            if (keep != kept) tellRadio(keep)
        }
    }

    /** One tick a second, but only while there is an SOS that needs it. */
    private fun keepTime() {
        if (ticker?.isActive == true || !(asker.isOpen || helper.needsTime)) return
        ticker = scope.launch {
            while (isActive) {
                val go = synchronized(s.lock) {
                    step()
                    (asker.isOpen || helper.needsTime).also { if (!it) ticker = null }
                }
                if (!go) return@launch
                delay(TICK_MS)
            }
        }
    }

    private fun step() {
        asker.tick()
        helper.tick()
        tellRadio(asker.keeps() + helper.keeps())
    }

    private fun tellRadio(keep: Set<String>) {
        kept = keep
        s.radio.setNeeds(asker.wants() + helper.wants(), keep)
    }

    // ---------------------------------------------------------------- the sender

    /** Goes out at once. No reason has to be picked. Any earlier SOS of this phone ends first. */
    fun startSos(category: SosCategory?, language: String) = locked {
        asker.start(category, language)
        // At once, or Bluetooth may close a connection that is just needed, to make room for this SOS.
        step()
    }

    /** Everything the sender has said so far. Whoever was asked sees it straight away. */
    fun say(text: String, language: String, category: SosCategory? = outgoing.value?.words?.category) = locked { asker.say(text, language, category) }
    fun askLoudlyAgain() = locked { asker.askLoudlyAgain() }
    fun cancelSos() = locked { asker.end() }
    fun markHelperHere() = locked { asker.helperIsHere() }

    // ---------------------------------------------------------------- the helper

    fun accept(sosIdHex: String): AcceptResult = locked { helper.accept(sosIdHex) }
    fun decline(sosIdHex: String) = locked { helper.decline(sosIdHex) }
    fun cannotGo(sosIdHex: String) = locked { helper.leave(sosIdHex) }
    fun stillGoing(sosIdHex: String) = locked { helper.stillGoing(sosIdHex) }

    /** Hides this SOS on this phone. The sender is not told, and it goes on to other phones. */
    fun hideBlocked(sosIdHex: String) = locked { helper.hide(sosIdHex) }

    /** Somebody was blocked or unblocked. */
    fun onBlocksChanged() = locked { helper.onBlocksChanged() }

    // ---------------------------------------------------------------- both

    fun sendChat(sosIdHex: String, text: String, language: String): Boolean = locked {
        if (text.isBlank()) false
        else if (asker.openIdHex == sosIdHex) asker.sendChat(text, language)
        else helper.sendChat(sosIdHex, text, language)
    }

    /** The user compared [code] in person and it is the same on both phones. */
    fun markNearbyVerified(sosIdHex: String, code: String) = locked {
        if (asker.openIdHex == sosIdHex) asker.codesMatch(code) else helper.codesMatch(sosIdHex, code)
    }

    // ---------------------------------------------------------------- connections

    override suspend fun onFrame(handle: SessionHandle, frame: ProtocolFrame) {
        val id = when (frame) {
            is SosOfferFrame -> frame.sosId
            is SosAcceptFrame -> frame.sosId
            is SosSimpleFrame -> frame.sosId
            is SosChatFrame -> frame.sosId
            is SosCancelFrame -> frame.sosId
            is SosCodeFrame -> frame.sosId
            is SosWordsFrame -> frame.sosId
            is SosStateFrame -> frame.sosId
            is SosSyncFrame -> frame.sosId
            is SosResumeFrame -> frame.sosId
            is SosBlockTagFrame -> frame.sosId
            is BlockKeyFrame -> frame.sosId ?: return
            else -> return
        }
        locked { if (!asker.onFrame(handle, id, frame)) helper.onFrame(handle, id, frame) }
    }

    override fun mustWork(handle: SessionHandle) = locked { asker.counts(handle) || helper.counts(handle) }

    override fun onSessionOpened(handle: SessionHandle) = locked {
        asker.onSessionOpened(handle)
        helper.onSessionOpened(handle)
    }

    override fun onSessionClosed(handle: SessionHandle) = locked {
        // The same phone may already be back on a newer connection.
        if (s.session(handle.peerSessionKey).let { it != null && it !== handle }) return@locked
        s.closeOutbox(handle.peerSessionKey)
        asker.onSessionClosed(handle)
        helper.onSessionClosed(handle)
    }

    private companion object {
        const val TICK_MS = 1_000L
    }
}
