package com.chmod777.itantra.sos

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.protocol.BlockKeyFrame
import com.chmod777.itantra.protocol.FrameType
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
import com.chmod777.itantra.rules.AskCandidate
import com.chmod777.itantra.rules.AskSchedule
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.session.signalIdHex
import com.chmod777.itantra.transport.SlidingWindowLimiter
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest

/** This phone's own SOS. Every method is called while holding the shared lock. */
internal class AskerSide(private val s: SosShared) {
    private class Asked(val receiving: SosReceiving, var sinceMs: Long, val counts: Boolean = true) {
        var sessionKey: String? = null
        var offeredAtMs = 0L
        var offered = false
        var confirmed = false
        var brokeOff = 0
    }

    private class Incident(
        val id: ByteArray,
        val seed: ByteArray,
        val publicKey: ByteArray,
        val startedWallMs: Long,
        val startedAtMs: Long,
        var words: SosWords,
    ) {
        val hex = id.toHex()
        var round = 0
        /** When the current round began. The number of phones asked grows from here. */
        var roundAtMs = startedAtMs
        /** When active asking last (re)started. It lasts a limited time. */
        var askingSinceMs = startedAtMs
        /** By short ID: phones chosen in this round, whether or not it has reached them yet. */
        val asked = HashMap<String, Asked>()
        val retryAt = HashMap<String, Long>()
        /** Those of [retryAt] that were never sent the SOS, because no connection to them got that far. */
        val neverMet = HashSet<String>()
        /** Those of [retryAt] that were sent the SOS and did not confirm it, with the connection it went to. */
        val unconfirmed = HashMap<String, String>()
        /** Connections that were given the SOS. Only these may answer it. */
        val askedSessions = HashSet<String>()
        /** Those of them that surely have it. */
        val receivedSessions = HashSet<String>()
        val declined = HashSet<String>()

        var helperKey: String? = null
        var helperShortId: String? = null
        var helperSecret: ByteArray? = null
        var promise: HelperPromise? = null
        var trust: SosTrustState? = null
        var code: CodeExchange? = null
        var codeRuns = 0
        val codeRunsBy = HashMap<String, Int>()
        var lastCodeAtMs = 0L
        /** How long each phone has been the helper before. */
        val heldMs = HashMap<String, Long>()
        /** Somebody was coming a moment ago. */
        var covered = false
        /** After "Ask other people": who is taken at once, and until when everyone else has to wait. */
        var goFirst = emptySet<String>()
        var othersFirstUntilMs = 0L
        val acceptsWaiting = LinkedHashMap<String, ByteArray>()

        val chat = ArrayList<SosChatLine>()
        var chatSequence = 0L
        /** By helper: the first of my lines meant for them, and the next line expected from them. */
        val chatFrom = HashMap<String, Long>()
        val expected = HashMap<String, Long>()
        var toldHelp = HelpState.NOBODY
    }

    private val schedule = AskSchedule(s.plan)
    private val chatLimiter = SlidingWindowLimiter(60_000, s.plan.sosChatPerMinute)
    private val frames = SlidingWindowLimiter(60_000, s.plan.sosFramesPerMinute)
    private val syncs = SlidingWindowLimiter(60_000, s.plan.sosSyncsPerMinute)
    private var incident: Incident? = null
    /** Ended SOS and the proof of it, for phones that were away when it ended. */
    private val ended = LinkedHashMap<String, ByteArray>()

    val state = MutableStateFlow<OutgoingSosState?>(null)
    val signal = MutableStateFlow(SosSignal.NONE)
    val isOpen: Boolean get() = incident != null
    val openIdHex: String? get() = incident?.hex

    fun restore(saved: List<SavedSos>) {
        saved.filter { it.mine }.forEach { sos ->
            sos.cancelSignature?.let { remember(sos.sosIdHex, it) }
            val seed = sos.signingSeed
            if (sos.endedWallMs != null || seed == null || incident != null) return@forEach
            val age = (s.clock.wallMs() - sos.startedWallMs).coerceAtLeast(0)
            incident = Incident(SosShared.bytes(sos.sosIdHex), seed, sos.publicKey, sos.startedWallMs, s.now - age, sos.words).also { own ->
                own.chat += sos.lines
                own.chatSequence = sos.lines.filter { it.fromMe }.maxOfOrNull { it.sequence + 1 } ?: 0
                own.roundAtMs = s.now
                // Somebody was on the way or there. They get the usual time to come back.
                sos.resumeSecret?.let { secret ->
                    own.helperKey = GONE
                    own.helperSecret = secret
                    own.chatFrom[GONE] = sos.chatFrom
                    own.expected[GONE] = sos.expected
                    own.promise = HelperPromise(s.plan, s.now).also { if (sos.arrived) it.arrived() else it.linkLost(s.now) }
                    own.trust = if (sos.verified) SosTrustState.NEARBY_DEVICE_VERIFIED else SosTrustState.ENCRYPTED_UNVERIFIED
                    own.toldHelp = helpForOthers(own)
                }
            }
        }
        publish()
    }

    fun start(category: SosCategory?, language: String) {
        end()
        val seed = Primitives.randomBytes(32)
        val publicKey = Primitives.ed25519PublicKey(seed)
        val own = Incident(SosShared.idFor(publicKey), seed, publicKey, s.clock.wallMs(), s.now, SosWords(0, language, category, ""))
        incident = own
        save(own)
        publish()
        s.metrics.record("sos_start", emptyMap())
    }

    fun say(text: String, language: String, category: SosCategory?) {
        val own = incident ?: return
        own.words = SosWords(own.words.sequence + 1, language, category, text)
        save(own)
        own.askedSessions.forEach { s.post(it, wordsFrame(own)) }
        publish()
    }

    /** Asks everyone again. Only the sender can start this. A helper who has not arrived makes way for it. */
    fun askLoudlyAgain() {
        val own = incident ?: return
        if (own.promise?.stateAt(s.now) == HelperPromise.State.COMING) {
            own.goFirst = own.receivedSessions - setOfNotNull(own.helperKey)
            own.othersFirstUntilMs = s.now + s.plan.othersFirstMs
            release(own)
        }
        own.round = (own.round + 1).coerceAtMost(SosOfferFrame.MAX_ROUND)
        own.roundAtMs = s.now
        own.askingSinceMs = s.now
        own.asked.clear()
        own.retryAt.clear()
        publish()
    }

    /** Only the person who sent an SOS can end it. Nothing of it stays behind for the next one. */
    fun end() {
        val own = incident ?: return
        val signature = Primitives.ed25519Sign(own.seed, Domains.SOS_CANCEL, SosCancelFrame.signedBytes(own.id))
        remember(own.hex, signature)
        incident = null
        save(own, endedWallMs = s.clock.wallMs(), cancelSignature = signature)
        own.seed.fill(0)
        s.radio.sessions().forEach { s.post(it.peerSessionKey, SosCancelFrame(own.id, signature)) }
        publish()
        s.events.tryEmit(SosEvent.Ended(own.hex))
        s.metrics.record("sos_end", emptyMap())
    }

    fun helperIsHere() {
        val own = incident ?: return
        val promise = own.promise ?: return
        promise.arrived()
        s.post(own.helperKey, SosSimpleFrame(FrameType.SOS_ARRIVED, own.id))
        save(own)
        publish()
    }

    /** [code] is what was on the screen. The helper may have changed in the moment before the tap. */
    fun codesMatch(code: String) {
        val own = incident?.takeIf { it.helperKey != null && it.code?.code == code } ?: return
        own.trust = SosTrustState.NEARBY_DEVICE_VERIFIED
        helperIsHere()
    }

    fun sendChat(text: String, language: String): Boolean {
        val own = incident?.takeIf { it.helperKey != null } ?: return false
        val line = SosChatLine(true, language, text, s.clock.wallMs(), own.chatSequence++)
        own.chat += line
        s.store.addLine(own.hex, line)
        s.post(own.helperKey, chatFrame(own, line))
        publish()
        return true
    }

    /** Something important can come from there at any moment: an accept, a code, a line of chat. */
    fun counts(handle: SessionHandle) = incident?.let { handle.peerSessionKey == it.helperKey || handle.peerSessionKey in it.askedSessions } == true

    /** Short IDs to connect to, and the helper whose connection matters most. */
    fun wants(): Set<String> {
        val own = incident ?: return emptySet()
        val linked = s.radio.sessions().map { it.signalIdHex }.toSet()
        val targets = own.asked.filter { !it.value.confirmed }.keys.map { it.substringBefore('~') }.toSet() + listOfNotNull(own.helperShortId)
        return targets - linked
    }

    /** The helper, and phones that are just being given the SOS. A silent phone does not hold its place for long. */
    fun keeps(): Set<String> {
        val own = incident ?: return emptySet()
        val justAsked = own.asked.filter { !it.value.confirmed && it.value.sessionKey != null && s.now - it.value.offeredAtMs < s.plan.sosVisitMs }
        return justAsked.keys.take(s.plan.linksForSosNearby).toSet() + listOfNotNull(helperName(own))
    }

    /** What its connection is called now, or its short ID when there is none. */
    private fun helperName(own: Incident) = s.session(own.helperKey)?.peerShortIdHex ?: own.helperShortId

    // ------------------------------------------------------------------ time

    fun tick() {
        val own = incident ?: return
        val now = s.now
        if (own.promise?.stateAt(now) == HelperPromise.State.RELEASED) release(own)
        if (own.acceptsWaiting.isNotEmpty() && now >= own.othersFirstUntilMs && isFree(own)) {
            own.acceptsWaiting.entries.firstNotNullOfOrNull { (key, secret) -> s.session(key)?.let { it to secret } }?.let { (handle, secret) -> take(own, handle, secret) }
            own.acceptsWaiting.clear()
        }
        // It could not be started before, because there had been too many.
        if (own.code == null) own.helperKey?.let(s::session)?.let { startCode(own, it) }
        if (stopsSearch(own)) {
            own.covered = true
            return publish()
        }
        if (own.covered) {
            own.covered = false
            own.askingSinceMs = now
        }
        if (now - own.askingSinceMs < s.plan.sosAskingMs) ask(own, now)
        publish()
    }

    private fun ask(own: Incident, now: Long) {
        own.retryAt.values.removeAll { it <= now }
        own.neverMet.retainAll(own.retryAt.keys)
        own.unconfirmed.keys.retainAll(own.retryAt.keys)
        val heard = s.radio.nearby()
        val silentAt = heard.mapNotNull { phone -> phone.silentAtMs?.let { phone.shortIdHex to it } }.toMap()
        own.asked.entries.filter { (id, asked) ->
            !asked.confirmed && (now - asked.sinceMs >= s.plan.askReachMs || asked.sessionKey == null && (silentAt[id] ?: Long.MIN_VALUE) >= asked.sinceMs)
        }.map { it.key }.forEach {
            // It never got there, or connected and said nothing. It has not been asked, and its place goes to another at once.
            val asked = own.asked.remove(it)
            own.retryAt[it] = now + s.plan.askRetryMs
            if (asked?.offered == false) own.neverMet += it else own.neverMet -= it
            asked?.sessionKey?.let { key -> own.unconfirmed[it] = key }
        }
        val sessions = s.radio.sessions()
        val byId = sessions.associateBy { it.peerShortIdHex }
        val candidates = heard.map {
            // What a connected phone said itself counts. A signal in its name may be fake: it can add to that, not take away.
            val said = byId[it.shortIdHex]?.capabilities?.receiving
            if (said == null) AskCandidate(it.shortIdHex, it.receiving, it.sosOpen, it.signalDbm, silent = it.silentAtMs != null)
            else AskCandidate(it.shortIdHex, maxOf(said, it.receiving), hasOwnSos = false, it.signalDbm, connected = true, doubtful = it.sosOpen || it.receiving < said)
        } + sessions.filter { session -> heard.none { it.shortIdHex == session.peerShortIdHex } }
            .map { AskCandidate(it.peerShortIdHex, it.capabilities.receiving, hasOwnSos = false, signalDbm = null, connected = true) }
        val declinedIds = sessions.filter { it.peerSessionKey in own.declined }.map { it.peerShortIdHex }
        // A phone that was only never met is asked as soon as it is connected. One that got the SOS and did not confirm it waits.
        val wait = own.retryAt.keys.filter { it !in own.neverMet || it !in byId }
        val skip = own.asked.keys + declinedIds + wait + listOfNotNull(own.helperShortId, helperName(own))
        val normal = own.asked.values.filter { it.receiving == SosReceiving.NORMAL && it.counts }
        val real = normal.count { it.confirmed || it.sessionKey != null || now - it.sinceMs < s.plan.askProveMs }
        // Phones that are connected already cost nothing. For the others there are only a few places.
        val (here, away) = schedule.next(now - own.roundAtMs, candidates, skip, normal.size, real).partition { it.connected }
        val places = (s.plan.askAtOnce - own.asked.count { !it.value.confirmed && it.key !in byId }).coerceAtLeast(0)
        (here + schedule.mix(away).take(places)).forEach { own.asked[it.key] = Asked(it.receiving, now, counts = !it.doubtful) }
        own.asked.forEach { (shortId, asked) ->
            if (asked.sessionKey == null) sessions.firstOrNull { it.peerShortIdHex == shortId }?.let { offer(own, asked, it) }
        }
    }

    private fun offer(own: Incident, asked: Asked, session: SessionHandle) {
        val signature = Primitives.ed25519Sign(
            own.seed, Domains.SOS_OFFER,
            SosOfferFrame.signedBytes(own.id, own.round, own.words.language, own.publicKey, session.handshakeHash),
        )
        val age = (s.now - own.startedAtMs).coerceIn(0, SosOfferFrame.MAX_AGE_MS)
        val offer = SosOfferFrame(own.id, own.round, own.words.language, age, own.publicKey, signature)
        if (s.post(session.peerSessionKey, offer, wordsFrame(own), SosStateFrame(own.id, helpForOthers(own)))) {
            asked.sessionKey = session.peerSessionKey
            asked.offeredAtMs = s.now
            asked.offered = true
            own.askedSessions += session.peerSessionKey
            s.metrics.record("sos_offer_tx", mapOf("link" to session.linkId))
        }
    }

    // -------------------------------------------------------------- the helper

    /** Nobody is coming, or whoever is has been out of contact or on the way for too long. The next accept is taken. */
    private fun isFree(own: Incident) = when (own.promise?.stateAt(s.now)) {
        HelperPromise.State.COMING, HelperPromise.State.ARRIVED -> false
        else -> true
    }

    /** Where passes are required, a helper without one stops nothing until the 6-digit code was compared. */
    private fun stopsSearch(own: Incident) =
        !isFree(own) && (s.proven(own.helperKey) || own.trust == SosTrustState.NEARBY_DEVICE_VERIFIED)

    private fun helpForOthers(own: Incident) = if (isFree(own) || stopsSearch(own)) help(own) else HelpState.NOBODY

    private fun take(own: Incident, handle: SessionHandle, secret: ByteArray) {
        val key = handle.peerSessionKey
        val again = own.helperKey == key
        if (!again) countTime(own)
        own.helperKey = key
        own.helperShortId = handle.signalIdHex
        own.helperSecret = secret
        if (!again) {
            own.promise = HelperPromise(s.plan, s.now, own.heldMs[key] ?: 0)
            own.trust = SosTrustState.ENCRYPTED_UNVERIFIED
            own.code = null
            // A new helper gets the conversation from here on, not what was said to someone else.
            own.chatFrom[key] = own.chatSequence
            own.acceptsWaiting.clear()
            s.events.tryEmit(SosEvent.HelperAccepted(own.hex))
        }
        save(own)
        confirm(own, handle, newConnection = !again)
    }

    /** The same helper on a new connection, after one of the two phones restarted. */
    private fun resume(own: Incident, handle: SessionHandle, frame: SosResumeFrame) {
        val secret = own.helperSecret ?: return
        if (own.promise == null || !MessageDigest.isEqual(frame.proof, SosResumeFrame.proof(true, own.id, secret, handle.handshakeHash))) return
        val old = own.helperKey ?: return
        val key = handle.peerSessionKey
        own.helperKey = key
        own.helperShortId = handle.signalIdHex
        own.askedSessions += key
        own.receivedSessions += key
        own.chatFrom[key] = own.chatFrom[old] ?: own.chatSequence
        own.expected[key] = own.expected[old] ?: 0
        own.promise?.linkBack(s.now)
        s.post(key, SosResumeFrame(own.id, SosResumeFrame.proof(false, own.id, secret, handle.handshakeHash)))
        confirm(own, handle)
    }

    private fun confirm(own: Incident, handle: SessionHandle, newConnection: Boolean = true) {
        s.post(handle.peerSessionKey, SosSimpleFrame(FrameType.SOS_CONFIRM, own.id), SosSyncFrame(own.id, own.expected[handle.peerSessionKey] ?: 0))
        if (own.promise?.stateAt(s.now) == HelperPromise.State.ARRIVED) s.post(handle.peerSessionKey, SosSimpleFrame(FrameType.SOS_ARRIVED, own.id))
        if (newConnection || own.code == null) startCode(own, handle)
    }

    private fun countTime(own: Incident) {
        own.promise?.let { own.heldMs[own.helperKey ?: return] = s.now - it.acceptedAtMs }
    }

    private fun release(own: Incident) {
        val key = own.helperKey
        countTime(own)
        own.covered = false
        own.helperKey = null
        own.helperShortId = null
        own.helperSecret = null
        own.promise = null
        own.trust = null
        own.code = null
        own.askingSinceMs = s.now
        s.post(key, SosStateFrame(own.id, HelpState.NOBODY))
        s.events.tryEmit(SosEvent.HelperGone(own.hex))
        s.metrics.record("sos_helper_released", emptyMap())
    }

    private fun startCode(own: Incident, handle: SessionHandle) {
        val runs = own.codeRunsBy[handle.peerSessionKey] ?: 0
        // Every run is one blind guess for someone in the middle. After too many there is one a minute, so a
        // stranger who used them all up cannot take the code away from the real helper.
        val many = own.codeRuns >= s.plan.maxCodeRunsPerSos || runs >= s.plan.maxCodeRunsPerHelper
        if (own.trust == SosTrustState.NEARBY_DEVICE_VERIFIED || many && s.now - own.lastCodeAtMs < s.plan.codeAgainAfterMs) return
        own.lastCodeAtMs = s.now
        own.codeRuns++
        own.codeRunsBy[handle.peerSessionKey] = runs + 1
        val exchange = CodeExchange.forAsker(handle.handshakeHash, own.id)
        own.code = exchange
        s.post(handle.peerSessionKey, SosCodeFrame(own.id, SosCodeFrame.Step.COMMIT, exchange.commit()))
    }

    // ------------------------------------------------------------------ radio

    /** True when the frame was about this phone's own SOS, open or ended. */
    fun onFrame(handle: SessionHandle, id: ByteArray, frame: ProtocolFrame): Boolean {
        val hex = id.toHex()
        val key = handle.peerSessionKey
        val own = incident?.takeIf { it.hex == hex }
        if (own == null) {
            val proof = ended[hex] ?: return false
            if (frame !is SosCancelFrame) s.post(key, SosCancelFrame(id, proof))
            return true
        }
        if (frame is SosResumeFrame) resume(own, handle, frame)
        if (key !in own.askedSessions) return true
        if (!frames.tryAcquire(key, s.now)) return true
        val fromHelper = own.helperKey == key
        when (frame) {
            is SosAcceptFrame -> {
                confirmReceived(own, key)
                own.declined -= key
                // The first accept wins. If that helper is out of contact or late, whoever accepts now takes over.
                val free = isFree(own) || !stopsSearch(own) && s.proven(key)
                val wait = s.now < own.othersFirstUntilMs && key !in own.goFirst
                when {
                    fromHelper || free && !wait -> take(own, handle, frame.resumeSecret)
                    !stopsSearch(own) && own.acceptsWaiting.size < MAX_WAITING -> own.acceptsWaiting[key] = frame.resumeSecret
                    else -> s.post(key, SosStateFrame(own.id, helpForOthers(own)))
                }
                s.metrics.record("sos_accept_rx", mapOf("taken" to (own.helperKey == key)))
            }
            is SosSimpleFrame -> when (frame.type) {
                FrameType.SOS_DECLINE -> {
                    own.declined += key
                    own.acceptsWaiting -= key
                }
                FrameType.SOS_GOING -> if (fromHelper) own.promise?.renewed(s.now)
                // A helper who leaves only releases themselves.
                FrameType.SOS_END -> if (fromHelper) {
                    own.declined += key
                    release(own)
                } else own.acceptsWaiting -= key
                else -> Unit
            }
            is SosSyncFrame -> {
                confirmReceived(own, key)
                if (fromHelper && syncs.tryAcquire(key, s.now)) {
                    val from = maxOf(frame.nextSequence, own.chatFrom[key] ?: own.chatSequence)
                    own.chat.filter { it.fromMe && it.sequence >= from }.forEach { s.post(key, chatFrame(own, it)) }
                }
            }
            is SosChatFrame -> if (fromHelper && frame.sequence >= (own.expected[key] ?: 0) && chatLimiter.tryAcquire(hex, s.now)) {
                own.expected[key] = frame.sequence + 1
                val line = SosChatLine(false, frame.language, frame.text, s.clock.wallMs(), frame.sequence)
                own.chat += line
                s.store.addLine(hex, line)
                save(own)
                s.events.tryEmit(SosEvent.ChatLine(hex, line))
            }
            is SosCodeFrame -> if (fromHelper && frame.step == SosCodeFrame.Step.NONCE) {
                own.code?.onNonce(frame.value)?.let { s.post(key, SosCodeFrame(own.id, SosCodeFrame.Step.REVEAL, it)) }
            }
            is BlockKeyFrame -> s.people.tagFor(frame.publicKey, frame.signature, handle.handshakeHash)?.let { s.post(key, SosBlockTagFrame(own.id, it)) }
            else -> Unit
        }
        publish()
        return true
    }

    private fun confirmReceived(own: Incident, key: String) {
        own.receivedSessions += key
        own.asked.values.filter { it.sessionKey == key }.forEach { it.confirmed = true }
    }

    fun onSessionOpened(handle: SessionHandle) {
        val own = incident ?: return
        val key = handle.peerSessionKey
        if (own.helperKey == key) {
            own.helperShortId = handle.signalIdHex
            own.promise?.linkBack(s.now)
            confirm(own, handle)
        } else if (key in own.receivedSessions) {
            s.post(key, wordsFrame(own), SosStateFrame(own.id, helpForOthers(own)))
            // It may now be known by a new short ID. It has still been asked.
            own.asked.getOrPut(handle.peerShortIdHex) { Asked(handle.capabilities.receiving, s.now) }.also { it.sessionKey = key; it.confirmed = true }
        }
        tick()
    }

    fun onSessionClosed(handle: SessionHandle) {
        val own = incident ?: return
        val key = handle.peerSessionKey
        // Not confirmed means it may never have arrived, so it is sent again on the next connection.
        own.asked.values.filter { it.sessionKey == key && !it.confirmed }.forEach {
            it.sessionKey = null
            // It gets the full time again on the next connection, but nobody can keep a turn for ever this way.
            if (++it.brokeOff <= MAX_BROKE_OFF) it.sinceMs = s.now
        }
        own.unconfirmed.filterValues { it == key }.keys.toList().forEach { own.unconfirmed -= it; own.retryAt -= it }
        if (own.helperKey == key) {
            // They may still be walking here. Others are asked only if they stay away.
            own.promise?.linkLost(s.now)
            own.code = null
        }
        publish()
    }

    // ------------------------------------------------------------------ state

    private fun help(own: Incident): HelpState = when (own.promise?.stateAt(s.now)) {
        null, HelperPromise.State.RELEASED -> HelpState.NOBODY
        HelperPromise.State.COMING -> HelpState.COMING
        HelperPromise.State.OUT_OF_CONTACT, HelperPromise.State.LATE -> HelpState.OUT_OF_CONTACT
        HelperPromise.State.ARRIVED -> HelpState.HERE
    }

    private fun publish() {
        val own = incident
        if (own == null) {
            state.value = null
            signal.value = SosSignal.NONE
            return
        }
        val help = help(own)
        val forOthers = helpForOthers(own)
        if (forOthers != own.toldHelp) {
            own.toldHelp = forOthers
            // Everyone else sees "Someone is coming", or that the place is free again.
            own.askedSessions.filter { it != own.helperKey }.forEach { s.post(it, SosStateFrame(own.id, forOthers)) }
            save(own)
        }
        signal.value = SosSignal(true, forOthers, own.startedAtMs)
        state.value = OutgoingSosState(
            sosIdHex = own.hex,
            words = own.words,
            startedAtMs = own.startedAtMs,
            help = help,
            helper = own.promise?.stateAt(s.now),
            askedCount = own.asked.values.count { it.confirmed },
            declinedCount = own.declined.size,
            quiet = !stopsSearch(own) && forOthers == HelpState.NOBODY && s.now - own.askingSinceMs >= s.plan.sosAskingMs,
            trust = own.trust,
            shortAuthString = own.code?.code,
            chat = own.chat.toList(),
            helperRealApp = own.helperKey?.let(s.people::isRealApp) == true,
            helperSinceMs = own.promise?.acceptedAtMs,
        )
    }

    private fun wordsFrame(own: Incident) = SosWordsFrame(own.id, own.words.sequence, own.words.language, own.words.category, own.words.text)
    private fun chatFrame(own: Incident, line: SosChatLine) = SosChatFrame(own.id, line.sequence, line.language, line.text)

    private fun remember(hex: String, proof: ByteArray) {
        ended[hex] = proof
        while (ended.size > MAX_ENDED) ended.remove(ended.keys.first())
    }

    private fun save(own: Incident, endedWallMs: Long? = null, cancelSignature: ByteArray? = null) = s.store.save(
        SavedSos(
            sosIdHex = own.hex, mine = true, publicKey = own.publicKey,
            signingSeed = if (endedWallMs == null) own.seed else null,
            cancelSignature = cancelSignature, personKey = null, words = own.words,
            startedWallMs = own.startedWallMs, endedWallMs = endedWallMs,
            phase = help(own).name, arrived = help(own) == HelpState.HERE,
            verified = own.trust == SosTrustState.NEARBY_DEVICE_VERIFIED,
            resumeSecret = if (endedWallMs == null) own.helperSecret else null, lines = own.chat,
            chatFrom = own.chatFrom[own.helperKey] ?: own.chatSequence, expected = own.expected[own.helperKey] ?: 0,
        ),
    )

    private companion object {
        const val MAX_ENDED = 200
        const val MAX_BROKE_OFF = 2
        const val MAX_WAITING = 20
        /** Stands in for a helper whose connection did not survive a restart. Never a real key. */
        const val GONE = "gone"
    }
}
