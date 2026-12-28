package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.protocol.BlockKeyFrame
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.SosAcceptFrame
import com.chmod777.itantra.protocol.SosBlockTagFrame
import com.chmod777.itantra.protocol.SosCancelFrame
import com.chmod777.itantra.protocol.SosChatFrame
import com.chmod777.itantra.protocol.SosCodeFrame
import com.chmod777.itantra.protocol.SosOfferFrame
import com.chmod777.itantra.protocol.SosResumeFrame
import com.chmod777.itantra.protocol.SosSimpleFrame
import com.chmod777.itantra.protocol.SosStateFrame
import com.chmod777.itantra.protocol.SosSyncFrame
import com.chmod777.itantra.protocol.SosWordsFrame
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SignalBand
import com.chmod777.itantra.rules.SosListItem
import com.chmod777.itantra.rules.SosListOrder
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.session.signalIdHex
import com.chmod777.itantra.sos.IncomingSos.Phase
import com.chmod777.itantra.transport.SlidingWindowLimiter
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

/** Other people's SOS on this phone. Every method is called while holding the shared lock. */
internal class HelperSide(private val s: SosShared, config: ProtocolConfig, private val receiving: () -> SosReceiving) {
    private class Entry(val hex: String, val publicKey: ByteArray, val startedAtMs: Long, val startedWallMs: Long) {
        val id: ByteArray = SosShared.bytes(hex)
        var sessionKey: String? = null
        var shortId: String? = null
        var personKey: String? = null
        var round = 0
        var words = SosWords(-1, "en", null, "")
        var phase = Phase.OFFERED
        /** As told by the sender's own phone. */
        var help = HelpState.NOBODY
        /** What only the Bluetooth signal says, when that is something else. */
        var hint: HelpState? = null
        val shownHelp get() = hint ?: help
        var comingSinceMs: Long? = null
        var signal: SignalBand? = null
        var lastHeardMs = 0L
        var trust = SosTrustState.ENCRYPTED_UNVERIFIED
        var code: CodeExchange? = null
        var codeRuns = 0
        var lastCodeAtMs = 0L
        var acceptedAtMs = 0L
        var secret: ByteArray? = null
        var goingDueMs: Long? = null
        /** "Still going" was tapped, and may not have reached the other phone. */
        var goingUnsent = false
        var saidGoingAtMs = -SURELY_SENT_MS
        var arrived = false
        var couldNotReach = false
        /** Not shown, heard or saved yet: it is still open whether this person is blocked. */
        var waitForTagUntilMs: Long? = null
        var blocked = false
        /** Blocked by the user when nothing was known to recognise the person by. It holds for this SOS, whoever they turn out to be. */
        var hidden = false
        /** It has a row on disk, which must never say something older than what is true now. */
        var stored = false
        var realApp = false
        /** Announced with the shared alarm only, for want of a pass. */
        var announcedUnproven = false
        var endedWallMs: Long? = null
        val chat = ArrayList<SosChatLine>()
        var chatSequence = 0L
        var expected = 0L
        val isOpen get() = phase != Phase.ENDED && phase != Phase.LOST
        val visible get() = waitForTagUntilMs == null && !blocked && !hidden
        /** This phone's user left, and the other phone could not be told yet. The secret proves later who is speaking. */
        val owesLeaving get() = phase == Phase.DECLINED && secret != null
        /** When that was said last. It counts only if the connection lives on for a while. */
        var saidLeavingAtMs: Long? = null
        /** Phones that were asked whether they are the one. After a few times without an answer they are not. */
        val askedToLeave = HashMap<String, Int>()
        val onTheWay get() = phase == Phase.ACCEPTED_WAITING || (phase == Phase.ACTIVE && !arrived)
    }

    private val entries = LinkedHashMap<String, Entry>()
    private val order = SosListOrder(s.plan)
    private val perPeer = SlidingWindowLimiter(60_000, config.maxSosRequestsPerPeerPerMinute)
    private val perPhone = SlidingWindowLimiter(60_000, s.plan.sosNewPerMinute)
    private val chatLimiter = SlidingWindowLimiter(60_000, s.plan.sosChatPerMinute)
    private val frames = SlidingWindowLimiter(60_000, s.plan.sosFramesPerMinute)
    private val syncs = SlidingWindowLimiter(60_000, s.plan.sosSyncsPerMinute)
    private val wordSaves = SlidingWindowLimiter(60_000, s.plan.sosWordsPerMinute)
    private val signalRings = SlidingWindowLimiter(s.plan.signalRingGapMs, 1)

    val state = MutableStateFlow<List<IncomingSos>>(emptyList())
    val needsTime: Boolean get() = entries.values.any { it.isOpen }
    val helpingSomeone: Boolean
        get() = entries.values.any { it.onTheWay || (it.phase == Phase.ACTIVE && s.now - it.lastHeardMs < s.plan.helpingSilentMs) }

    fun restore(saved: List<SavedSos>) {
        saved.filter { !it.mine }.forEach { sos ->
            val age = (s.clock.wallMs() - sos.startedWallMs).coerceAtLeast(0)
            entries[sos.sosIdHex] = Entry(sos.sosIdHex, sos.publicKey, s.now - age, sos.startedWallMs).also { e ->
                e.personKey = sos.personKey
                e.words = sos.words
                e.stored = true
                e.hidden = sos.phase == HIDDEN
                e.phase = if (e.hidden) (if (sos.endedWallMs != null) Phase.ENDED else if (sos.resumeSecret != null) Phase.DECLINED else Phase.LOST) else Phase.entries.firstOrNull { it.name == sos.phase } ?: Phase.LOST
                e.arrived = sos.arrived
                e.secret = sos.resumeSecret
                e.endedWallMs = sos.endedWallMs
                e.lastHeardMs = s.now
                e.acceptedAtMs = s.now
                e.blocked = sos.personKey?.let(s.people::isBlocked) == true
                if (sos.verified) e.trust = SosTrustState.NEARBY_DEVICE_VERIFIED
                if (e.phase == Phase.ACTIVE && !e.arrived) e.goingDueMs = s.now + s.plan.helperPromptAfterMs
                if (e.phase == Phase.ACTIVE) e.help = if (e.arrived) HelpState.HERE else HelpState.COMING
                e.chat += sos.lines
                e.chatSequence = sos.lines.filter { it.fromMe }.maxOfOrNull { it.sequence + 1 } ?: 0
                e.expected = sos.lines.filter { !it.fromMe }.maxOfOrNull { it.sequence + 1 } ?: 0
                // Older versions kept them as they were before the block: as helped, or as open long after the end.
                if (e.blocked && e.isOpen && !e.owesLeaving) {
                    if (e.phase == Phase.ACTIVE) leaving(e) else stopHelping(e, Phase.LOST)
                    save(e)
                }
            }
        }
        publish()
    }

    // ------------------------------------------------------------ what the user does

    fun accept(hex: String): AcceptResult {
        val e = entries[hex]?.takeIf { it.visible } ?: return AcceptResult.NOT_POSSIBLE
        if (e.phase == Phase.ACTIVE || e.phase == Phase.ACCEPTED_WAITING) return AcceptResult.ACCEPTED
        if (!e.isOpen) return AcceptResult.NOT_POSSIBLE
        if (entries.values.any { it.onTheWay }) return AcceptResult.ALREADY_GOING_TO_SOMEONE
        // The other phone may still take this one for its helper. The old secret is what it knows it by.
        val secret = e.secret?.takeIf { e.owesLeaving && e.saidLeavingAtMs == null } ?: Primitives.randomBytes(SosAcceptFrame.SECRET_BYTES)
        e.phase = Phase.ACCEPTED_WAITING
        e.acceptedAtMs = s.now
        e.couldNotReach = false
        e.secret = secret
        s.post(e.sessionKey, SosAcceptFrame(e.id, secret))
        s.metrics.record("sos_accept_tx", emptyMap())
        save(e)
        publish()
        return AcceptResult.ACCEPTED
    }

    fun decline(hex: String) {
        val e = entries[hex]?.takeIf { it.phase == Phase.OFFERED } ?: return
        e.phase = Phase.DECLINED
        s.post(e.sessionKey, SosSimpleFrame(FrameType.SOS_DECLINE, e.id))
        save(e)
        publish()
    }

    /** "I can't go", or leaving after having arrived. The SOS goes on without this phone. */
    fun leave(hex: String) {
        val e = entries[hex]?.takeIf { it.phase == Phase.ACTIVE || it.phase == Phase.ACCEPTED_WAITING } ?: return
        leaving(e)
        save(e)
        publish()
    }

    private fun leaving(e: Entry) {
        val secret = e.secret
        stopHelping(e, Phase.DECLINED)
        e.secret = secret
        e.askedToLeave.clear()
        sayLeaving(e)
    }

    /** Until the other phone knows, it may go on showing a helper who is not there, and ask nobody else. */
    private fun sayLeaving(e: Entry) {
        e.saidLeavingAtMs = if (s.post(e.sessionKey, SosSimpleFrame(FrameType.SOS_END, e.id))) s.now else null
    }

    fun stillGoing(hex: String) {
        val e = entries[hex]?.takeIf { it.phase == Phase.ACTIVE && it.goingDueMs != null } ?: return
        e.goingDueMs = s.now + s.plan.helperPromptAfterMs
        e.saidGoingAtMs = s.now
        e.goingUnsent = !s.post(e.sessionKey, SosSimpleFrame(FrameType.SOS_GOING, e.id))
        publish()
    }

    /** Matching on this phone alone stops no timer: only the person who asked can say who arrived. */
    fun codesMatch(hex: String, code: String) {
        val e = entries[hex]?.takeIf { it.phase == Phase.ACTIVE && it.code?.code == code } ?: return
        e.trust = SosTrustState.NEARBY_DEVICE_VERIFIED
        save(e)
        publish()
    }

    fun sendChat(hex: String, text: String, language: String): Boolean {
        val e = entries[hex]?.takeIf { it.phase == Phase.ACTIVE } ?: return false
        val line = SosChatLine(true, language, text, s.clock.wallMs(), e.chatSequence++)
        e.chat += line
        s.store.addLine(hex, line)
        s.post(e.sessionKey, chatFrame(e, line))
        publish()
        return true
    }

    fun hide(hex: String) {
        val e = entries[hex] ?: return
        if (e.phase == Phase.ACTIVE || e.phase == Phase.ACCEPTED_WAITING) leave(hex)
        if (e.personKey == null) e.hidden = true else e.blocked = true
        save(e)
        publish()
    }

    fun onBlocksChanged() {
        entries.values.forEach { e -> e.personKey?.let { e.blocked = s.people.isBlocked(it) } }
        entries.values.filter { it.blocked }.map { it.hex }.forEach(::leave)
        publish()
    }

    private fun stopHelping(e: Entry, next: Phase) {
        e.phase = next
        e.goingDueMs = null
        e.goingUnsent = false
        e.arrived = false
        e.secret = null
        e.code = null
        e.help = HelpState.NOBODY
        e.hint = null
        e.comingSinceMs = null
    }

    // ------------------------------------------------------------------ time and radio

    fun tick() {
        val now = s.now
        val heard = s.radio.nearby().associateBy { it.shortIdHex }
        val linked = s.radio.sessions().map { it.peerSessionKey }.toSet()
        entries.values.filter { e -> e.waitForTagUntilMs.let { it != null && (now >= it || e.personKey != null && proven(e)) } }.forEach(::announce)
        // A pass can take a while. One that comes late earns the SOS its own alarm after all.
        entries.values.filter { it.announcedUnproven && it.visible && proven(it) }.forEach {
            it.announcedUnproven = false
            ask(it, "/pass")
        }
        entries.values.filter { it.isOpen }.forEach { e ->
            val phone = e.shortId?.let { heard[it] }
            e.signal = phone?.signalDbm?.let { SignalBand.of(it, s.plan) }
            if (phone != null || e.sessionKey in linked) e.lastHeardMs = now
            // The signal is a hint for people who are not in contact. A real connection says more.
            if (phone != null && phone.sosOpen && e.sessionKey !in linked && !e.onTheWay && e.phase != Phase.ACTIVE) setHint(e, phone.help)
            if (e.owesLeaving && e.saidLeavingAtMs.let { it != null && now - it >= SURELY_SENT_MS }) {
                e.secret = null
                save(e)
            }
            if (e.phase == Phase.ACCEPTED_WAITING && now - e.acceptedAtMs >= s.plan.acceptReachMs) {
                stopHelping(e, Phase.OFFERED)
                e.couldNotReach = true
                save(e)
            }
            // Out of contact and past the time limit: the sender has let this helper go by now.
            val due = e.goingDueMs
            if (e.phase == Phase.ACTIVE && due != null && e.sessionKey !in linked && now - due >= s.plan.helperAnswerWindowMs) {
                stopHelping(e, Phase.OFFERED)
                save(e)
            }
            if (!e.onTheWay && now - e.lastHeardMs >= s.plan.sosUnheardLostMs) {
                stopHelping(e, Phase.LOST)
                save(e)
            }
        }
        publish()
    }

    fun wants(): Set<String> {
        val sessions = s.radio.sessions()
        val linkedKeys = sessions.map { it.peerSessionKey }.toSet()
        val linkedIds = sessions.map { it.signalIdHex }.toSet()
        val going = entries.values.filter { (it.onTheWay || it.phase == Phase.ACTIVE) && it.sessionKey !in linkedKeys }
        val heard = s.radio.nearby().associateBy { it.shortIdHex }
        // After a restart the other phone has a new short ID, so any phone with an open SOS may be the one.
        val maybe = if (going.all { it.shortId in heard }) emptyList() else heard.values.filter { it.sosOpen }.map { it.shortIdHex }
        // Nothing depends on it at once, so only phones that are near, and not for ever: this keeps live calls waiting.
        val leaving = entries.values.filter { it.owesLeaving && it.sessionKey !in linkedKeys }.flatMap { e ->
            (e.shortId?.takeIf { it in heard }?.let(::listOf) ?: heard.values.filter { it.sosOpen }.map { it.shortIdHex })
                .filter { (e.askedToLeave[it] ?: 0) < MAX_ASKED_TO_LEAVE }
        }
        // It no longer signals an SOS. Ask it directly, one at a time, before believing that.
        val over = entries.values.firstOrNull { e -> e.isOpen && e.sessionKey !in linkedKeys && e.shortId?.let { heard[it]?.sosOpen == false } == true }
        // Only a signal says that someone is helping there. A first responder's alarm goes on until that is known for sure.
        val unsure = entries.values.firstOrNull { e -> receiving() == SosReceiving.FIRST_RESPONDER && e.phase == Phase.OFFERED && e.hint != null && e.sessionKey !in linkedKeys && e.shortId in heard }
        return (going.mapNotNull { it.shortId } + maybe + leaving + listOfNotNull(over?.shortId, unsure?.shortId)).toSet() - linkedIds
    }

    /** An open SOS that is known from there, or that its signal tells of although nothing came of it yet. */
    fun counts(handle: SessionHandle) = entries.values.any { it.isOpen && it.sessionKey == handle.peerSessionKey } ||
        s.radio.nearby().any { it.shortIdHex == handle.signalIdHex && it.sosOpen }

    fun keeps(): Set<String> = entries.values.filter { it.onTheWay || it.phase == Phase.ACTIVE }.mapNotNull { s.session(it.sessionKey)?.peerShortIdHex ?: it.shortId }.toSet()

    fun onSessionOpened(handle: SessionHandle) {
        entries.values.filter { it.isOpen }.forEach { e ->
            if (e.sessionKey == handle.peerSessionKey) {
                e.shortId = handle.signalIdHex
                sendGoing(e)
                if (e.owesLeaving) sayLeaving(e)
                val secret = e.secret
                if (e.phase == Phase.ACCEPTED_WAITING && secret != null) s.post(e.sessionKey, SosAcceptFrame(e.id, secret))
                else s.post(e.sessionKey, SosSyncFrame(e.id, e.expected))
                // The answer may have been lost with the last connection.
                if (e.personKey == null) askForTag(e, handle)
            } else if (e.secret != null && s.session(e.sessionKey) == null) {
                if (e.owesLeaving) e.askedToLeave.merge(handle.signalIdHex, 1, Int::plus)
                e.secret?.let { s.post(handle.peerSessionKey, SosResumeFrame(e.id, SosResumeFrame.proof(true, e.id, it, handle.handshakeHash))) }
            }
        }
        // The sender may have restarted, and so look like a new phone. If their SOS is over, they can prove it.
        entries.values.filter { it.isOpen && it.sessionKey != handle.peerSessionKey && s.session(it.sessionKey) == null }.take(MAX_QUESTIONS)
            .forEach { s.post(handle.peerSessionKey, SosSyncFrame(it.id, it.expected)) }
    }

    /** An answer the user gave without a connection. Reconnecting alone is no answer. */
    private fun sendGoing(e: Entry) {
        if (e.goingUnsent && e.phase == Phase.ACTIVE) e.goingUnsent = !s.post(e.sessionKey, SosSimpleFrame(FrameType.SOS_GOING, e.id))
    }

    fun onSessionClosed(handle: SessionHandle) {
        entries.values.filter { it.sessionKey == handle.peerSessionKey }.forEach {
            it.code = null
            if (s.now - it.saidGoingAtMs < SURELY_SENT_MS) it.goingUnsent = true
            it.saidLeavingAtMs = null
        }
        publish()
    }

    // ------------------------------------------------------------------ frames

    fun onFrame(handle: SessionHandle, id: ByteArray, frame: ProtocolFrame) {
        if (frame is SosOfferFrame) return onOffer(handle, frame)
        val hex = id.toHex()
        val key = handle.peerSessionKey
        val e = entries[hex]
        if (frame is SosCancelFrame) {
            if (e != null && e.isOpen && Primitives.ed25519Verify(e.publicKey, Domains.SOS_CANCEL, SosCancelFrame.signedBytes(e.id), frame.signature)) onEnded(e)
            return
        }
        if (e != null && frame is SosResumeFrame) {
            val secret = e.secret ?: return
            if (MessageDigest.isEqual(frame.proof, SosResumeFrame.proof(false, e.id, secret, handle.handshakeHash))) {
                e.sessionKey = key
                e.shortId = handle.signalIdHex
                sendGoing(e)
                if (e.owesLeaving) sayLeaving(e)
            }
            return
        }
        if (e == null || e.sessionKey != key || !frames.tryAcquire(key, s.now)) return
        when (frame) {
            is SosWordsFrame -> if (frame.sequence > e.words.sequence) {
                e.words = SosWords(frame.sequence, frame.language, frame.category, frame.text)
                if (wordSaves.tryAcquire(key, s.now)) save(e)
            }
            is SosStateFrame -> onState(e, frame.help)
            is SosBlockTagFrame -> if (e.personKey == null) {
                val tag = frame.tag.toHex()
                e.personKey = tag
                e.blocked = s.people.isBlocked(tag)
                if (e.blocked) leave(hex)
                if (e.waitForTagUntilMs != null && (e.blocked || proven(e))) announce(e) else save(e)
            }
            is SosSyncFrame -> if (e.phase == Phase.ACTIVE && syncs.tryAcquire(key, s.now)) {
                e.chat.filter { it.fromMe && it.sequence >= frame.nextSequence }.forEach { s.post(key, chatFrame(e, it)) }
            }
            is SosChatFrame -> if (e.phase == Phase.ACTIVE && frame.sequence >= e.expected && chatLimiter.tryAcquire(hex, s.now)) {
                e.expected = frame.sequence + 1
                val line = SosChatLine(false, frame.language, frame.text, s.clock.wallMs(), frame.sequence)
                e.chat += line
                s.store.addLine(hex, line)
                s.events.tryEmit(SosEvent.ChatLine(hex, line))
            }
            is SosCodeFrame -> onCode(e, handle, frame)
            is SosSimpleFrame -> when (frame.type) {
                FrameType.SOS_CONFIRM -> onConfirm(e, handle)
                FrameType.SOS_ARRIVED -> if (e.phase == Phase.ACTIVE) {
                    e.arrived = true
                    e.goingDueMs = null
                    e.help = HelpState.HERE
                    save(e)
                }
                else -> Unit
            }
            else -> Unit
        }
        publish()
    }

    private fun onOffer(handle: SessionHandle, frame: SosOfferFrame) {
        val key = handle.peerSessionKey
        if (!perPeer.tryAcquire(key, s.now)) return
        if (!SosShared.idFor(frame.incidentPublicKey).contentEquals(frame.sosId) ||
            !Primitives.ed25519Verify(frame.incidentPublicKey, Domains.SOS_OFFER, frame.signedBytes(handle.handshakeHash), frame.signature)
        ) {
            s.metrics.record("sos_offer_bad_signature", emptyMap())
            return
        }
        val hex = frame.sosId.toHex()
        val known = entries[hex]
        if (known == null) {
            if (receiving() == SosReceiving.OFF) return
            if (!perPhone.tryAcquire("new", s.now) || !makeRoom()) return
            // A phone has one SOS at a time, and ends the last one before it starts the next.
            entries.values.filter { it.sessionKey == key && it.phase == Phase.OFFERED }.forEach(::lose)
        } else if (known.phase == Phase.ENDED) return
        val e = known ?: Entry(hex, frame.incidentPublicKey, s.now - frame.ageMs, s.clock.wallMs() - frame.ageMs).also {
            it.words = SosWords(-1, frame.language, null, "")
            entries[hex] = it
        }
        e.sessionKey = key
        e.shortId = handle.signalIdHex
        e.lastHeardMs = s.now
        if (e.phase == Phase.LOST) e.phase = Phase.OFFERED
        // Being asked again while already going there is answered by the phone itself.
        val secret = e.secret
        if (e.onTheWay && secret != null) s.post(key, SosAcceptFrame(e.id, secret)) else s.post(key, SosSyncFrame(e.id, e.expected))
        val again = known != null && frame.round > e.round
        e.round = frame.round
        val asksForTag = e.personKey == null && askForTag(e, handle)
        if (known == null) {
            if (!asksForTag && proven(e)) announce(e) else e.waitForTagUntilMs = s.now + s.plan.blockTagWaitMs
        } else if (again && e.visible) ask(e)
        save(e)
        publish()
        s.metrics.record("sos_offer_rx", mapOf("link" to handle.linkId))
    }

    /** False when this phone has no use for a tag. */
    private fun askForTag(e: Entry, handle: SessionHandle): Boolean {
        val key = s.people.keyFor(handle.handshakeHash) ?: return false
        s.post(handle.peerSessionKey, BlockKeyFrame(FrameType.SOS_BLOCK_KEY, e.id, key.publicKey, key.signature))
        return true
    }

    private fun lose(e: Entry) {
        stopHelping(e, Phase.LOST)
        e.waitForTagUntilMs = null
        save(e)
    }

    /** With a full list, the oldest one that nobody here touched and whose phone has gone silent is shown as lost. It comes back when heard again. */
    private fun makeRoom(): Boolean {
        val open = entries.values.filter { it.isOpen && !it.blocked && !it.hidden }
        if (open.size < s.plan.sosListMaxOpen) return true
        val linked = s.radio.sessions().map { it.peerSessionKey }.toSet()
        val silent = open.filter { it.phase == Phase.OFFERED && it.sessionKey !in linked && s.now - it.lastHeardMs >= s.plan.sosSilentMs }.minByOrNull { it.lastHeardMs }
        lose(silent ?: return false)
        return true
    }

    /** The user may see and hear it now, unless they blocked this person. */
    private fun announce(e: Entry) {
        e.waitForTagUntilMs = null
        if (e.visible) ask(e)
        save(e)
    }

    private fun ask(e: Entry, more: String = "") {
        if (e.phase != Phase.OFFERED) return
        val proven = proven(e)
        if (!proven) e.announcedUnproven = true
        s.events.tryEmit(SosEvent.Asked(e.hex, "${e.hex}/${e.round}$more", e.personKey, proven))
    }

    private fun proven(e: Entry) = e.realApp || s.proven(e.sessionKey)

    private fun onConfirm(e: Entry, handle: SessionHandle) {
        when (e.phase) {
            Phase.ACCEPTED_WAITING -> {
                e.phase = Phase.ACTIVE
                e.goingDueMs = s.now + s.plan.helperPromptAfterMs
                e.help = HelpState.COMING
                e.comingSinceMs = s.now
                save(e)
            }
            Phase.ACTIVE -> Unit
            // No accept from this phone stands behind it, or it has been taken back.
            else -> {
                s.post(handle.peerSessionKey, SosSimpleFrame(FrameType.SOS_END, e.id))
                return
            }
        }
        s.post(handle.peerSessionKey, SosSyncFrame(e.id, e.expected))
    }

    private fun onState(e: Entry, help: HelpState) {
        // This is only ever sent to phones that are not the helper, so an accept from here is over.
        if (e.phase == Phase.ACTIVE || e.phase == Phase.ACCEPTED_WAITING && help != HelpState.NOBODY && help != HelpState.OUT_OF_CONTACT) {
            stopHelping(e, Phase.OFFERED)
            save(e)
        }
        setHelp(e, help)
    }

    private fun setHelp(e: Entry, help: HelpState) {
        val shown = e.shownHelp
        val before = e.help
        e.help = help
        e.hint = null
        // Measured against what the sender's phone said last, not against a signal, which could have been faked to keep this quiet.
        if (before != help || shown != help) helpChanged(e, before, help, ring = true)
    }

    /** Good enough for the words and the order in the list. Whether this phone may help is never decided by it. */
    private fun setHint(e: Entry, help: HelpState) {
        val before = e.shownHelp
        e.hint = help.takeIf { it != e.help }
        if (before != help) helpChanged(e, before, help, ring = false)
    }

    private fun helpChanged(e: Entry, before: HelpState, help: HelpState, ring: Boolean) {
        e.comingSinceMs = if (help == HelpState.COMING) s.now else null
        val wasCovered = before == HelpState.COMING || before == HelpState.HERE
        if (wasCovered && (help == HelpState.NOBODY || help == HelpState.OUT_OF_CONTACT) && e.phase == Phase.OFFERED && e.visible &&
            (ring || signalRings.tryAcquire(e.hex, s.now))
        ) {
            s.events.tryEmit(SosEvent.NeedsHelpAgain(e.hex, proven(e)))
        }
    }

    private fun onEnded(e: Entry) {
        stopHelping(e, Phase.ENDED)
        e.endedWallMs = s.clock.wallMs()
        save(e)
        s.events.tryEmit(SosEvent.Ended(e.hex))
        publish()
    }

    private fun onCode(e: Entry, handle: SessionHandle, frame: SosCodeFrame) {
        if (e.phase != Phase.ACTIVE) return
        when (frame.step) {
            SosCodeFrame.Step.COMMIT -> {
                if (e.codeRuns >= s.plan.maxCodeRunsPerSos && s.now - e.lastCodeAtMs < s.plan.codeAgainAfterMs) return
                e.lastCodeAtMs = s.now
                e.codeRuns++
                val exchange = CodeExchange.forHelper(handle.handshakeHash, e.id)
                e.code = exchange
                exchange.onCommit(frame.value)?.let { s.post(handle.peerSessionKey, SosCodeFrame(e.id, SosCodeFrame.Step.NONCE, it)) }
            }
            SosCodeFrame.Step.REVEAL -> e.code?.onReveal(frame.value)
            SosCodeFrame.Step.NONCE -> Unit
        }
    }

    // ------------------------------------------------------------------ state

    private fun publish() {
        // Someone still asking for help is never dropped to make room, and no chat is ever dropped.
        entries.values.filter { it.blocked && it.chat.isEmpty() }.dropLast(MAX_BLOCKED).forEach {
            entries.remove(it.hex)
            if (it.stored) s.store.forgetWithoutChat(it.hex)
        }
        val excess = entries.size - s.plan.sosListKeep
        if (excess > 0) entries.values.filter { !it.isOpen && it.chat.isEmpty() }.take(excess).forEach {
            entries.remove(it.hex)
            s.store.forgetWithoutChat(it.hex)
        }
        val now = s.now
        val open = order.sort(
            entries.values.filter { it.isOpen && it.visible }.map { e ->
                SosListItem(e.hex, e.shownHelp, e.comingSinceMs?.let { now - it } ?: 0, e.signal, now - e.startedAtMs)
            },
        ).map { entries.getValue(it.id) }
        state.value = (open + entries.values.filter { !it.isOpen && it.visible }.reversed()).map { e ->
            if (e.sessionKey?.let(s.people::isRealApp) == true) e.realApp = true
            IncomingSos(
                sosIdHex = e.hex, personKey = e.personKey, words = e.words, startedAtMs = e.startedAtMs, phase = e.phase,
                help = e.shownHelp, comingSinceMs = e.comingSinceMs, signal = e.signal, trust = e.trust, shortAuthString = e.code?.code,
                chat = e.chat.toList(), stillGoingDueAtMs = e.goingDueMs, arrived = e.arrived, couldNotReach = e.couldNotReach,
                realApp = e.realApp, toldHelp = e.help,
            )
        }
    }

    private fun chatFrame(e: Entry, line: SosChatLine) = SosChatFrame(e.id, line.sequence, line.language, line.text)

    private fun save(e: Entry) {
        // Nothing new of a blocked person is kept. What was there before the block goes on being true.
        if (e.waitForTagUntilMs != null || e.blocked && !e.stored) return
        e.stored = true
        s.store.save(saved(e))
    }

    private fun saved(e: Entry) = SavedSos(
            sosIdHex = e.hex, mine = false, publicKey = e.publicKey, signingSeed = null, cancelSignature = null, personKey = e.personKey,
            words = e.words, startedWallMs = e.startedWallMs, endedWallMs = e.endedWallMs, phase = if (e.hidden) HIDDEN else e.phase.name, arrived = e.arrived,
            verified = e.trust == SosTrustState.NEARBY_DEVICE_VERIFIED, resumeSecret = e.secret, lines = e.chat,
    )

    private companion object {
        /** A connection that ends this soon after something was sent may have lost it. */
        const val SURELY_SENT_MS = 10_000L
        const val MAX_QUESTIONS = 20
        const val MAX_ASKED_TO_LEAVE = 3
        const val MAX_BLOCKED = 50
        /** Instead of a phase, on disk. */
        const val HIDDEN = "HIDDEN"
    }
}
