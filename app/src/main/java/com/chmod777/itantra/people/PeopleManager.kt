package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.identity.IdentityCapsuleV1
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.SignedCapsule
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.identity.TrustedContactStore
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.AppPassFrame
import com.chmod777.itantra.protocol.BlockKeyFrame
import com.chmod777.itantra.protocol.FrameType
import com.chmod777.itantra.protocol.PersonBlockTagFrame
import com.chmod777.itantra.protocol.PersonCardFrame
import com.chmod777.itantra.protocol.PersonCardFrame.Purpose
import com.chmod777.itantra.protocol.PersonCodeFrame
import com.chmod777.itantra.protocol.PersonNearbyFrame
import com.chmod777.itantra.protocol.PersonSimpleFrame
import com.chmod777.itantra.protocol.ProtocolFrame
import com.chmod777.itantra.protocol.cbor.MalformedInputException
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SignalBand
import com.chmod777.itantra.session.SessionFeature
import com.chmod777.itantra.session.SessionHandle
import com.chmod777.itantra.session.signalIdHex
import com.chmod777.itantra.sos.SosRadio
import com.chmod777.itantra.transport.SlidingWindowLimiter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.MessageDigest

/** Someone was just added. Shown on both phones, with Undo. */
data class AddedPerson(
    val nodeIdHex: String,
    val name: String,
    val scanned: Boolean,
    /** An older contact this may be, now with another key: the same phone, or only the same name. */
    val older: Older? = null,
    /** Nobody was added: the user has blocked this person, or this phone. */
    val blocked: Boolean = false,
    /** A second phone had read the same code, so it is not certain which of them was meant. */
    val twoPhones: Boolean = false,
) {
    data class Older(val nodeIdHex: String, val name: String, val samePhone: Boolean)
}

sealed interface ScanState {
    data object Idle : ScanState
    /** [slow] means it is taking longer than usual, and still being tried. */
    data class Trying(val name: String, val slow: Boolean) : ScanState
    data class Failed(val why: Why) : ScanState

    enum class Why { NOT_A_CODE, OWN_CODE, OLD_OR_USED, NOT_REACHED }
}

/** A stranger who wants to message this phone. Kept in memory only, until the user says yes. */
data class PersonRequest(
    val id: String,
    val name: String,
    val realApp: Boolean,
    /** A contact is called the same. It may be someone pretending. */
    val sameNameAsContact: Boolean,
)

data class PersonNearby(
    val shortIdHex: String,
    /** Only known while the other phone has this same page open. */
    val name: String?,
    val signal: SignalBand?,
    val asked: Asked,
) {
    enum class Asked { NO, CONNECTING, WAITING, NOT_REACHED }
}

/**
 * Adding people and showing the pass. Plain Kotlin, no Android.
 *
 * A person's card only ever goes to one phone over one encrypted connection, signed for exactly that
 * connection, so whoever gets it can neither pass it on nor pretend to be that person.
 */
class PeopleManager(
    private val scope: CoroutineScope,
    private val clock: DtnClock,
    private val metrics: MetricsSink,
    private val radio: SosRadio,
    private val identity: () -> LocalIdentity,
    private val ownShortId: () -> ByteArray,
    private val contacts: TrustedContactStore,
    private val blocks: BlockStore,
    private val tags: BlockTags,
    private val pass: PassHolder = PassHolder.None,
    private val passCheck: PassCheck = PassCheck(emptyList()),
    private val plan: PlanConfig = PlanConfig.DEFAULT,
) : SessionFeature {
    /** Something about a block became known by itself, without the user. */
    val blocksChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val frameTypes = setOf(
        FrameType.APP_PASS, FrameType.PERSON_BLOCK_KEY_ASK, FrameType.PERSON_BLOCK_KEY, FrameType.PERSON_CODE_ASK,
        FrameType.PERSON_CODE_SHOWN, FrameType.PERSON_CODE_REFUSED, FrameType.PERSON_CODE_DONE, FrameType.PERSON_CARD, FrameType.PERSON_NEARBY,
        FrameType.PERSON_BLOCK_TAG,
    )

    private class Shown(val secret: ByteArray, val untilMs: Long) {
        val id = PersonCode.idOf(secret).toHex()
        var usedBy: String? = null
        /** It is this code that made them "Verified". */
        var madeVerified = false
    }

    private class Scan(val code: PersonCode, val person: IdentityCapsuleV1, val sinceMs: Long) {
        val asked = HashSet<String>()
        /** The connection over which the person in the code proved to be there. */
        var shownBy: String? = null
    }

    private class Ask(val sinceMs: Long) {
        var sessionKey: String? = null
        /** The card is out on the connection [sessionKey]. */
        var sent = false
        /** It got there at least once, so the other phone knows. */
        var arrived = false
        var givenUp = false
    }

    private class Request(var sessionKey: String, val device: String, val person: IdentityCapsuleV1, val tagHex: String?)

    private val lock = Any()
    private val shown = ArrayList<Shown>()
    private var showing = false
    private var scan: Scan? = null
    private var looking = false
    private val names = HashMap<String, String>()
    private val asks = HashMap<String, Ask>()
    private val waiting = LinkedHashMap<String, Request>()
    /** Tags and identities the user said no to. They are not told and cannot ask again for a while. */
    private val refused = HashMap<String, Long>()
    private val realApps = HashSet<String>()
    private val passSeen = HashSet<String>()
    private var undo: (() -> Unit)? = null
    /** By connection: who was just added over it, and may still say how a block would recognise them. */
    private val addedOver = HashMap<String, ByteArray>()
    private val perSession = SlidingWindowLimiter(60_000, plan.personFramesPerMinute)
    private val requestsPerPhone = SlidingWindowLimiter(60_000, plan.personRequestsPerMinute)
    private val requestsPerSession = SlidingWindowLimiter(60_000, plan.personRequestsPerConnection)
    private var ticker: Job? = null

    private val mutableCode = MutableStateFlow<String?>(null)
    /** The text for the QR code while it is on the screen. It changes every few minutes. */
    val code: StateFlow<String?> = mutableCode
    private val mutableScan = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = mutableScan
    private val mutableAdded = MutableStateFlow<AddedPerson?>(null)
    val added: StateFlow<AddedPerson?> = mutableAdded
    private val mutableRequests = MutableStateFlow<List<PersonRequest>>(emptyList())
    val requests: StateFlow<List<PersonRequest>> = mutableRequests
    private val mutableNearby = MutableStateFlow<List<PersonNearby>>(emptyList())
    val nearby: StateFlow<List<PersonNearby>> = mutableNearby
    private val mutableWants = MutableStateFlow<Set<String>>(emptySet())
    /** Short IDs this needs a connection to. */
    val wants: StateFlow<Set<String>> = mutableWants
    private val mutableReal = MutableStateFlow<Set<String>>(emptySet())
    /** Connections whose other end showed a good pass. */
    val realAppSessions: StateFlow<Set<String>> = mutableReal

    private inline fun <T> locked(block: () -> T): T = synchronized(lock) {
        try {
            block()
        } finally {
            publish()
            keepTime()
        }
    }

    // ------------------------------------------------------------------ the QR code

    fun startShowing() = locked {
        showing = true
        renewCode()
    }

    /** Codes already shown stay good until their time is up: the other phone may still be connecting. */
    fun stopShowing() = locked {
        showing = false
        mutableCode.value = null
    }

    private fun renewCode() {
        val now = clock.elapsedMs()
        val fresh = Shown(Primitives.randomBytes(PersonCode.SECRET_BYTES), now + plan.personCodeMs)
        shown += fresh
        mutableCode.value = PersonCode(identity().signedCapsule(), fresh.secret, ownShortId()).encode()
    }

    /** [text] was read by the camera. */
    fun onScanned(text: String) = locked {
        val (code, person) = try {
            PersonCode.decode(text)
        } catch (_: MalformedInputException) {
            mutableScan.value = ScanState.Failed(ScanState.Why.NOT_A_CODE)
            return@locked
        }
        if (person.nodeId.contentEquals(identity().nodeId)) {
            mutableScan.value = ScanState.Failed(ScanState.Why.OWN_CODE)
            return@locked
        }
        scan = Scan(code, person, clock.elapsedMs())
        mutableScan.value = ScanState.Trying(nameOf(person), slow = false)
        askAboutCode()
    }

    fun stopScan() = locked {
        scan = null
        mutableScan.value = ScanState.Idle
    }

    /** Whoever shows the code answers. The question itself says nothing about either person. */
    private fun askAboutCode() {
        val current = scan ?: return
        radio.sessions().filter { current.asked.add(it.peerSessionKey) }.forEach { send(it, PersonCodeFrame(FrameType.PERSON_CODE_ASK, current.code.id)) }
    }

    private fun onCodeAsk(handle: SessionHandle, frame: PersonCodeFrame) {
        // Also for a code that is too old. The other phone believes a no only from the person in the code.
        if (shown.none { it.id == frame.codeId.toHex() }) return
        send(handle, PersonCodeFrame(FrameType.PERSON_CODE_SHOWN, frame.codeId, identity().sign(Domains.PERSON_SHOWING, handle.handshakeHash + frame.codeId)))
    }

    private fun refuse(handle: SessionHandle, mine: Shown) =
        send(handle, PersonCodeFrame(FrameType.PERSON_CODE_REFUSED, PersonCode.idOf(mine.secret), codeProof(mine.secret, FrameType.PERSON_CODE_REFUSED, handle)))

    /** The other phone proved to be the one whose code was scanned. Now it may learn who I am. */
    private fun onCodeShown(handle: SessionHandle, frame: PersonCodeFrame) {
        val current = scan?.takeIf { it.code.id.contentEquals(frame.codeId) } ?: return
        if (!Primitives.ed25519Verify(current.person.signingPublicKey, Domains.PERSON_SHOWING, handle.handshakeHash + frame.codeId, frame.proof)) return
        current.shownBy = handle.peerSessionKey
        val card = identity().signedCapsule().encode()
        send(handle, card(handle, Purpose.SCANNED, frame.codeId, card, codeProof(current.code.secret, FrameType.PERSON_CARD, handle, card), blockTag = null))
    }

    private fun onScannedCard(handle: SessionHandle, frame: PersonCardFrame, person: IdentityCapsuleV1) {
        val mine = shown.firstOrNull { it.id == frame.codeId.toHex() } ?: return
        if (!MessageDigest.isEqual(frame.proof, codeProof(mine.secret, FrameType.PERSON_CARD, handle, frame.capsule))) return
        val node = person.nodeId.toHex()
        // It works once. The same person may ask again, because the answer can get lost.
        if (clock.elapsedMs() >= mine.untilMs) return refuse(handle, mine)
        if (mine.usedBy != null && mine.usedBy != node) {
            doubt(mine)
            return refuse(handle, mine)
        }
        val again = mine.usedBy == node
        mine.usedBy = node
        if (!again) {
            mine.madeVerified = contacts.byNodeId(person.nodeId)?.trustMethod != TrustMethod.QR_VERIFIED
            add(person, scanned = true, tagHex = null, handle)
            // The next person needs a fresh code.
            if (showing) renewCode()
        }
        send(handle, PersonCodeFrame(FrameType.PERSON_CODE_DONE, frame.codeId, codeProof(mine.secret, FrameType.PERSON_CODE_DONE, handle)))
    }

    /** Two phones read one code: someone took a picture of it. Which of them the user met, only the user knows. */
    private fun doubt(mine: Shown) {
        if (!mine.madeVerified) return
        mine.madeVerified = false
        val first = contacts.byNodeId(bytes(mine.usedBy ?: return)) ?: return
        contacts.upsert(first.with(trustMethod = TrustMethod.NEARBY))
        undo = { contacts.remove(first.nodeId) }
        mutableAdded.value = AddedPerson(first.nodeId.toHex(), first.localName, scanned = false, twoPhones = true)
        metrics.record("person_code_twice", emptyMap())
    }

    private fun onCodeAnswer(handle: SessionHandle, frame: PersonCodeFrame) {
        // The secret alone proves nothing: whoever made or photographed the code knows it. The person in it must have answered here.
        val current = scan?.takeIf { it.code.id.contentEquals(frame.codeId) } ?: return
        if (current.shownBy != handle.peerSessionKey) return
        if (!MessageDigest.isEqual(frame.proof, codeProof(current.code.secret, frame.type, handle))) return
        scan = null
        if (frame.type == FrameType.PERSON_CODE_REFUSED) {
            mutableScan.value = ScanState.Failed(ScanState.Why.OLD_OR_USED)
        } else {
            mutableScan.value = ScanState.Idle
            add(current.person, scanned = true, tagHex = null, handle)
        }
    }

    private fun codeProof(secret: ByteArray, type: FrameType, handle: SessionHandle, extra: ByteArray = ByteArray(0)) =
        Primitives.hmacSha256(secret, Domains.PERSON_CODE, byteArrayOf(type.wire.toByte()), handle.handshakeHash, extra)

    // ------------------------------------------------------------------ people nearby

    fun startLooking() = locked {
        looking = true
        radio.sessions().forEach { send(it, PersonNearbyFrame(true, identity().displayNameHint)) }
    }

    fun stopLooking() = locked {
        looking = false
        names.clear()
        radio.sessions().forEach { send(it, PersonNearbyFrame(false, "")) }
    }

    /** The user tapped someone nearby. */
    fun ask(shortIdHex: String) = locked {
        if (asks[shortIdHex].let { it == null || it.givenUp }) asks[shortIdHex] = Ask(clock.elapsedMs())
        pushAsks()
    }

    private fun pushAsks() {
        val sessions = radio.sessions()
        asks.forEach { (shortId, ask) ->
            if (ask.sessionKey != null || ask.givenUp) return@forEach
            val handle = sessions.firstOrNull { it.peerShortIdHex == shortId } ?: sessions.firstOrNull { it.signalIdHex == shortId } ?: return@forEach
            ask.sessionKey = handle.peerSessionKey
            askForBlockKey(handle)
        }
    }

    private fun askForBlockKey(handle: SessionHandle) = send(handle, PersonSimpleFrame(FrameType.PERSON_BLOCK_KEY_ASK))

    /** The receiver's key is here, so the card can go out together with the tag. */
    private fun onBlockKey(handle: SessionHandle, frame: BlockKeyFrame) {
        val tag = tags.tagFor(frame.publicKey, frame.signature, handle.handshakeHash)
        if (handle.peerSessionKey in addedOver) tag?.let { send(handle, PersonBlockTagFrame(it)) }
        val ask = asks.values.firstOrNull { it.sessionKey == handle.peerSessionKey && !it.sent && !it.givenUp } ?: return
        ask.sent = true
        ask.arrived = true
        send(handle, card(handle, Purpose.ASK, ByteArray(0), identity().signedCapsule().encode(), ByteArray(0), tag))
    }

    private fun onBlockTag(handle: SessionHandle, tagHex: String) {
        val contact = contacts.byNodeId(addedOver[handle.peerSessionKey] ?: return) ?: return
        if (contact.blockTagHex != null) return
        blocks.blocked().firstOrNull { it.tagHex == tagHex }?.let { known ->
            // The same phone with a new name and key. The block is about the phone.
            contacts.remove(contact.nodeId)
            sayBlocked(contact.nodeId.toHex(), known.label)
            return
        }
        contacts.upsert(contact.with(blockTagHex = tagHex))
        // The same phone under an older key: they reinstalled, or changed who they say they are.
        val older = contacts.all().firstOrNull { it.blockTagHex == tagHex && it != contact } ?: return
        mutableAdded.value = mutableAdded.value?.takeIf { it.nodeIdHex == contact.nodeId.toHex() }
            ?.copy(older = AddedPerson.Older(older.nodeId.toHex(), older.localName, samePhone = true)) ?: mutableAdded.value
    }

    private fun onAskCard(handle: SessionHandle, frame: PersonCardFrame, person: IdentityCapsuleV1) {
        val tagHex = frame.blockTag.takeIf { it.isNotEmpty() }?.toHex()
        val node = person.nodeId.toHex()
        val now = clock.elapsedMs()
        // Nobody is told that they are blocked or were refused. A former contact has always been answered at once, and still is.
        blockOn(person)?.let {
            // Blocked before the tag of their phone was known. From now on the block also holds for an SOS and after a reinstall.
            if (it.tagHex == null && tagHex != null) blockOnce(BlockedPerson(it.id, it.label, tagHex, it.contact, it.wasContact, it.sinceWallMs, it.sos || blocks.blocksSos(tagHex))).also { blocksChanged.tryEmit(Unit) }
            return if (it.wasContact) sayYes(handle) else Unit
        }
        if (tagHex != null && blocks.isBlocked(tagHex)) return
        if (listOfNotNull(tagHex, node).any { (refused[it] ?: 0) > now }) return
        contacts.byNodeId(person.nodeId)?.let {
            if (it.blockTagHex == null && tagHex != null) contacts.upsert(it.with(blockTagHex = tagHex))
            return sayYes(handle)
        }
        waiting[node]?.let {
            // The same person on a new connection. The answer has to go there.
            it.sessionKey = handle.peerSessionKey
            return
        }
        if (tagHex != null && waiting.values.any { it.tagHex == tagHex }) return
        if (!requestsPerSession.tryAcquire(handle.peerSessionKey, now) || !requestsPerPhone.tryAcquire(handle.sourceKey, now)) return
        // One device is one person, however often it connects. So nobody uses up the room of others.
        waiting.values.removeAll { it.sessionKey == handle.peerSessionKey || it.device == handle.sourceKey }
        if (waiting.size >= plan.personRequestsMax) waiting.remove(waiting.entries.firstOrNull { session(it.value.sessionKey) == null }?.key ?: return)
        waiting[node] = Request(handle.peerSessionKey, handle.sourceKey, person, tagHex)
        metrics.record("person_request", emptyMap())
    }

    fun accept(requestId: String) = locked {
        val request = waiting.remove(requestId) ?: return@locked
        val handle = session(request.sessionKey)
        add(request.person, scanned = false, tagHex = request.tagHex, handle)
        // Out of range just now: they ask again next time, and get their yes without another question.
        handle?.let(::sayYes)
    }

    /** They are not told. */
    fun decline(requestId: String) = locked {
        val request = waiting.remove(requestId) ?: return@locked
        val until = clock.elapsedMs() + plan.personRefusedMs
        listOfNotNull(request.tagHex, request.person.nodeId.toHex()).forEach { refused[it] = until }
    }

    fun blockRequest(requestId: String) = locked {
        val request = waiting.remove(requestId) ?: return@locked
        val contact = contact(request.person, scanned = false, tagHex = request.tagHex, realApp = false)
        blocks.block(BlockedPerson(contact.nodeId.toHex(), contact.localName, request.tagHex, contact, wasContact = false, clock.wallMs()))
    }

    private fun sayYes(handle: SessionHandle) =
        send(handle, card(handle, Purpose.YES, ByteArray(0), identity().signedCapsule().encode(), ByteArray(0), null))

    private fun onYesCard(handle: SessionHandle, person: IdentityCapsuleV1) {
        // Only an answer to something this phone asked on this very connection.
        val shortId = asks.entries.firstOrNull { it.value.sessionKey == handle.peerSessionKey && it.value.sent }?.key ?: return
        asks.remove(shortId)
        add(person, scanned = false, tagHex = null, handle)
    }

    // ------------------------------------------------------------------ contacts

    private fun contact(person: IdentityCapsuleV1, scanned: Boolean, tagHex: String?, realApp: Boolean): TrustedContact =
        TrustedContact.fromVerifiedCapsule(person, nameOf(person), clock.wallMs(), if (scanned) TrustMethod.QR_VERIFIED else TrustMethod.NEARBY, tagHex, realApp)

    private fun blockOn(person: IdentityCapsuleV1) = blocks.blocked().firstOrNull { it.contact?.nodeId.contentEquals(person.nodeId) }

    private fun sayBlocked(node: String, label: String) {
        undo = null
        mutableAdded.value = AddedPerson(node, label, scanned = false, blocked = true)
    }

    private fun add(person: IdentityCapsuleV1, scanned: Boolean, tagHex: String?, handle: SessionHandle?) {
        blockOn(person)?.let {
            // A block ends only when the user lifts it. The other phone sees nothing unusual.
            handle?.let(::askForBlockKey)
            return sayBlocked(person.nodeId.toHex(), it.label)
        }
        val known = contacts.byNodeId(person.nodeId)
        val fresh = contact(person, scanned, tagHex, handle != null && handle.peerSessionKey in realApps)
        if (known != null) {
            // A scan upgrades someone who was only tapped. Nothing ever downgrades, and the name stays the user's.
            contacts.upsert(fresh.with(known.localName, if (scanned) TrustMethod.QR_VERIFIED else known.trustMethod, tagHex ?: known.blockTagHex, known.createdAtWallMs, known.realApp || fresh.realApp))
            exchangeTags(handle, person)
            undo = { contacts.upsert(known) }
            mutableAdded.value = AddedPerson(known.nodeId.toHex(), known.localName, scanned)
            return
        }
        val older = contacts.all().let { all ->
            all.firstOrNull { tagHex != null && it.blockTagHex == tagHex }?.let { AddedPerson.Older(it.nodeId.toHex(), it.localName, samePhone = true) }
                ?: all.firstOrNull { looksLikeSameName(it.localName, fresh.localName) }?.let { AddedPerson.Older(it.nodeId.toHex(), it.localName, samePhone = false) }
        }
        contacts.upsert(fresh)
        exchangeTags(handle, person)
        undo = { contacts.remove(fresh.nodeId) }
        mutableAdded.value = AddedPerson(fresh.nodeId.toHex(), fresh.localName, scanned, older)
        metrics.record("person_added", mapOf("scanned" to scanned))
    }

    /** So that a block made later still holds after the other person reinstalls. Each gives the other a tag. */
    private fun exchangeTags(handle: SessionHandle?, person: IdentityCapsuleV1) {
        if (handle == null) return
        addedOver[handle.peerSessionKey] = person.nodeId
        askForBlockKey(handle)
    }

    /** Takes back what [added] says. */
    fun undoAdded() = locked {
        undo?.invoke()
        undo = null
        mutableAdded.value = null
    }

    fun addedSeen() = locked {
        undo = null
        mutableAdded.value = null
    }

    fun blockContact(nodeIdHex: String, alsoSos: Boolean = true) = locked {
        val contact = contacts.byNodeId(bytes(nodeIdHex)) ?: return@locked
        blockOnce(BlockedPerson(nodeIdHex, contact.localName, contact.blockTagHex, contact, wasContact = true, clock.wallMs(), alsoSos))
        removeBlocked(contact)
    }

    /** An Undo that is still on the screen must not bring them back. */
    private fun removeBlocked(contact: TrustedContact) {
        contacts.remove(contact.nodeId)
        if (mutableAdded.value?.nodeIdHex != contact.nodeId.toHex()) return
        undo = null
        mutableAdded.value = null
    }

    /** Whoever sent an SOS. All that is known of them is [tagHex], unless they are a contact. */
    fun blockPhone(tagHex: String) = locked {
        val contact = contacts.all().firstOrNull { it.blockTagHex == tagHex }
        val known = blocks.blocked().firstOrNull { it.tagHex == tagHex }
        // Until now only their messages were blocked. They keep their name, and one tap undoes it all.
        if (known != null && contact == null) blocks.setBlocksSos(known.id, true)
        else blockOnce(BlockedPerson(contact?.nodeId?.toHex() ?: tagHex, contact?.localName ?: "Someone who sent an SOS", tagHex, contact, wasContact = contact != null, clock.wallMs()))
        contact?.let(::removeBlocked)
        waiting.values.removeAll { it.tagHex == tagHex }
    }

    /** One phone is blocked once, wherever that was done. Only contacts keep an entry each, because an entry is what brings them back. */
    private fun blockOnce(person: BlockedPerson) {
        if (person.tagHex != null) blocks.blocked().filter { it.tagHex == person.tagHex && it.id != person.id && !it.wasContact }.forEach { blocks.unblock(it.id) }
        blocks.block(person)
        blocks.setBlocksSos(person.id, person.sos)
    }

    fun unblock(id: String) = locked {
        val chosen = blocks.blocked().firstOrNull { it.id == id } ?: return@locked
        blocks.blocked().filter { it.id == id || chosen.tagHex != null && it.tagHex == chosen.tagHex }.forEach { person ->
            blocks.unblock(person.id)
            person.contact?.takeIf { person.wasContact }?.let { contacts.upsert(it) }
        }
    }

    // ------------------------------------------------------------------ connections

    private fun card(handle: SessionHandle, purpose: Purpose, codeId: ByteArray, capsule: ByteArray, proof: ByteArray, blockTag: ByteArray?) = PersonCardFrame(
        purpose, codeId, capsule, identity().sign(Domains.PERSON_CARD, cardBytes(handle, purpose, codeId)), proof, blockTag ?: ByteArray(0),
    )

    private fun cardBytes(handle: SessionHandle, purpose: Purpose, codeId: ByteArray) = byteArrayOf(purpose.wire.toByte()) + handle.handshakeHash + codeId

    /** The person whose card this is, if they themselves sent it over this connection. */
    private fun personIn(handle: SessionHandle, frame: PersonCardFrame): IdentityCapsuleV1? = try {
        SignedCapsule.decode(frame.capsule).verify().takeIf {
            Primitives.ed25519Verify(it.signingPublicKey, Domains.PERSON_CARD, cardBytes(handle, frame.purpose, frame.codeId), frame.signature) &&
                // My own card, sent back to me.
                !it.nodeId.contentEquals(identity().nodeId)
        }
    } catch (_: MalformedInputException) {
        null
    }

    override suspend fun onFrame(handle: SessionHandle, frame: ProtocolFrame) {
        if (frame is AppPassFrame) return onPass(handle, frame)
        locked {
            if (!perSession.tryAcquire(handle.peerSessionKey, clock.elapsedMs())) return@locked
            when (frame) {
                is PersonSimpleFrame -> tags.keyFor(handle.handshakeHash).let { send(handle, BlockKeyFrame(FrameType.PERSON_BLOCK_KEY, null, it.publicKey, it.signature)) }
                is BlockKeyFrame -> onBlockKey(handle, frame)
                is PersonCodeFrame -> when (frame.type) {
                    FrameType.PERSON_CODE_ASK -> onCodeAsk(handle, frame)
                    FrameType.PERSON_CODE_SHOWN -> onCodeShown(handle, frame)
                    else -> onCodeAnswer(handle, frame)
                }
                is PersonCardFrame -> personIn(handle, frame)?.let { person ->
                    when (frame.purpose) {
                        Purpose.SCANNED -> onScannedCard(handle, frame, person)
                        Purpose.ASK -> onAskCard(handle, frame, person)
                        Purpose.YES -> onYesCard(handle, person)
                    }
                }
                is PersonNearbyFrame -> onNearby(handle, frame)
                is PersonBlockTagFrame -> onBlockTag(handle, frame.tag.toHex())
                else -> Unit
            }
        }
    }

    private fun onNearby(handle: SessionHandle, frame: PersonNearbyFrame) {
        if (!looking) return
        val first = handle.peerSessionKey !in names
        if (!frame.looking) names.remove(handle.peerSessionKey) else {
            names[handle.peerSessionKey] = safePersonName(frame.name).ifEmpty { "Someone" }
            // They opened the page after me, and do not know my name yet.
            if (first) send(handle, PersonNearbyFrame(true, identity().displayNameHint))
        }
    }

    private fun onPass(handle: SessionHandle, frame: AppPassFrame) {
        // Checking is slow, and a real app shows its pass once per connection.
        if (!synchronized(lock) { passSeen.add(handle.peerSessionKey) }) return
        if (!passCheck.isReal(frame.pass, frame.proof, handle.handshakeHash, !handle.weCalled, clock.wallMs(), pass.pass)) {
            metrics.record("pass_refused", mapOf("link" to handle.linkId))
            return
        }
        locked { if (session(handle.peerSessionKey) != null) realApps += handle.peerSessionKey }
    }

    /** A message that this contact wrote came straight from their own phone, over [sessionKey]. */
    fun onHeardFrom(contact: TrustedContact, sessionKey: String) = locked {
        if (sessionKey !in realApps) return@locked
        contacts.byNodeId(contact.nodeId)?.takeIf { !it.realApp }?.let { contacts.upsert(it.with(realApp = true)) }
    }

    override fun onSessionOpened(handle: SessionHandle) {
        locked {
            askAboutCode()
            pushAsks()
            if (looking) send(handle, PersonNearbyFrame(true, identity().displayNameHint))
        }
        val own = pass.pass ?: return
        scope.launch {
            // Secure hardware can take a good part of a second.
            pass.sign(PassCheck.proofBytes(handle.handshakeHash, handle.weCalled))?.let { send(handle, AppPassFrame(own, it)) }
        }
    }

    override fun onSessionClosed(handle: SessionHandle) = locked {
        val key = handle.peerSessionKey
        if (session(key).let { it != null && it !== handle }) return@locked
        realApps -= key
        passSeen -= key
        names -= key
        scan?.let {
            it.asked.remove(key)
            if (it.shownBy == key) it.shownBy = null
        }
        addedOver -= key
        asks.values.filter { it.sessionKey == key }.forEach {
            it.sessionKey = null
            it.sent = false
        }
    }

    private fun session(key: String) = radio.sessions().firstOrNull { it.peerSessionKey == key }

    private fun send(handle: SessionHandle, frame: ProtocolFrame) {
        scope.launch { runCatching { handle.sendFrame(frame) }.onFailure { metrics.record("person_send_failed", mapOf("frame" to frame.type.name)) } }
    }

    // ------------------------------------------------------------------ time and state

    private val busy get() = showing || scan != null || looking || asks.values.any { !it.givenUp && !it.arrived } || shown.isNotEmpty()

    private fun keepTime() {
        if (ticker?.isActive == true || !busy) return
        ticker = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val go = synchronized(lock) {
                    tick()
                    publish()
                    busy.also { if (!it) ticker = null }
                }
                if (!go) return@launch
            }
        }
    }

    private fun tick() {
        val now = clock.elapsedMs()
        // Kept a little longer than they are good for, so that a late scan hears "too old" and not nothing.
        shown.removeAll { now >= it.untilMs + plan.personCodeMs }
        if (showing && shown.none { it.usedBy == null && it.untilMs - now > plan.personCodeMs / 2 }) renewCode()
        refused.values.removeAll { it <= now }
        scan?.let {
            when {
                now - it.sinceMs >= plan.personScanMs -> {
                    scan = null
                    mutableScan.value = ScanState.Failed(ScanState.Why.NOT_REACHED)
                }
                now - it.sinceMs >= plan.personSlowMs -> mutableScan.value = ScanState.Trying(nameOf(it.person), slow = true)
            }
        }
        askAboutCode()
        pushAsks()
        asks.values.filter { !it.arrived && now - it.sinceMs >= plan.personReachMs }.forEach {
            it.givenUp = true
            it.sessionKey = null
        }
        asks.entries.removeIf { now - it.value.sinceMs >= plan.personRefusedMs }
    }

    private fun publish() {
        val sessions = radio.sessions()
        val linked = sessions.associateBy { it.peerShortIdHex }
        val heard = radio.nearby()
        val byId = heard.associateBy { it.shortIdHex }
        mutableReal.value = realApps.toSet()
        mutableRequests.value = waiting.map { (id, r) -> request(id, r) }
        mutableNearby.value = if (!looking) emptyList() else (byId.keys + linked.keys).map { id ->
            val ask = asks[id]
            PersonNearby(
                id, linked[id]?.let { names[it.peerSessionKey] }, byId[id]?.signalDbm?.let { SignalBand.of(it, plan) },
                when {
                    ask == null -> PersonNearby.Asked.NO
                    ask.givenUp -> PersonNearby.Asked.NOT_REACHED
                    !ask.arrived -> PersonNearby.Asked.CONNECTING
                    else -> PersonNearby.Asked.WAITING
                },
            )
        }.sortedWith(compareBy({ it.name == null }, { it.signal?.ordinal ?: SignalBand.entries.size }, { it.shortIdHex }))
        val wanted = LinkedHashSet<String>()
        scan?.code?.shortId?.toHex()?.let { id ->
            // Its signal may have changed since the code was drawn. Then anyone near may be the one.
            if (id in byId || byId.isEmpty()) wanted += id else wanted += closest(heard.map { it.shortIdHex to it.signalDbm })
        }
        wanted += asks.filter { !it.value.arrived && !it.value.givenUp }.keys
        if (looking) wanted += closest(heard.map { it.shortIdHex to it.signalDbm })
        mutableWants.value = wanted.map { it.substringBefore('~') }.toSet() - sessions.map { it.signalIdHex }.toSet()
    }

    private fun request(id: String, r: Request): PersonRequest {
        val name = nameOf(r.person)
        return PersonRequest(id, name, r.sessionKey in realApps, contacts.all().any { looksLikeSameName(it.localName, name) })
    }

    private fun nameOf(person: IdentityCapsuleV1) = safePersonName(person.displayNameHint).ifEmpty { "Someone" }

    private fun closest(heard: List<Pair<String, Int?>>) = heard.sortedByDescending { it.second ?: -200 }.take(plan.personNearbyLinks).map { it.first }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private companion object {
        const val TICK_MS = 1_000L
    }
}
