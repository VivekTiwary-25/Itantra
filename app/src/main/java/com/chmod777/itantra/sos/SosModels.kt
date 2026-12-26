package com.chmod777.itantra.sos

import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.SignalBand
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.SessionHandle

/** Trust labels shown to users. Neither says that a person is safe, only what was compared. */
enum class SosTrustState(val label: String) {
    ENCRYPTED_UNVERIFIED("Encrypted connection — identity not verified"),
    NEARBY_DEVICE_VERIFIED("Nearby device verified"),
}

/** [sequence] counts each side's own lines, so a line resent after a lost link is shown once. */
data class SosChatLine(val fromMe: Boolean, val language: String, val text: String, val wallMs: Long, val sequence: Long = 0)

/** What the sender has said so far. All of it is optional. */
data class SosWords(val sequence: Long, val language: String, val category: SosCategory?, val text: String) {
    val isEmpty: Boolean get() = category == null && text.isBlank()
}

/** The sender's own SOS. Null when there is none. */
data class OutgoingSosState(
    val sosIdHex: String,
    val words: SosWords,
    /** On this phone's monotonic clock. */
    val startedAtMs: Long,
    val help: HelpState,
    val helper: HelperPromise.State?,
    /** Phones that really received it, never phones that merely might have. */
    val askedCount: Int,
    val declinedCount: Int,
    /** The asking time is over. It still signals, silently, until the sender ends it. */
    val quiet: Boolean,
    val trust: SosTrustState?,
    val shortAuthString: String?,
    val chat: List<SosChatLine>,
    /** The helper's app showed a good pass. It says nothing about the person. */
    val helperRealApp: Boolean = false,
    /** When the present helper accepted. */
    val helperSinceMs: Long? = null,
) {
    /** Someone accepted and is not lost. Only then may a screen say that someone is coming. */
    val someoneIsComing: Boolean get() = help == HelpState.COMING || help == HelpState.HERE
    /** Then the chat, the code and "Helper is here" stay on the screen, also while others are asked. */
    val hasHelper: Boolean get() = someoneIsComing || helper == HelperPromise.State.LATE
}

/** Someone else's SOS, as this phone knows it. */
data class IncomingSos(
    val sosIdHex: String,
    /** Something stable about the sender when known, so that one person's alerts can be grouped. */
    val personKey: String?,
    val words: SosWords,
    val startedAtMs: Long,
    val phase: Phase,
    val help: HelpState,
    val comingSinceMs: Long?,
    /** Null when the phone cannot be heard at the moment. */
    val signal: SignalBand?,
    val trust: SosTrustState,
    val shortAuthString: String?,
    val chat: List<SosChatLine>,
    /** On this phone's monotonic clock: when to ask "Still going?". Null when no timer runs. */
    val stillGoingDueAtMs: Long?,
    val arrived: Boolean,
    /** The last accept never got through. */
    val couldNotReach: Boolean,
    /** Their app showed a good pass. It says nothing about the person. */
    val realApp: Boolean = false,
    /** What the sender's own phone said. [help] may come from a Bluetooth signal, which anyone can fake. */
    val toldHelp: HelpState = help,
) {
    enum class Phase { OFFERED, ACCEPTED_WAITING, ACTIVE, DECLINED, ENDED, LOST }

    val isOpen: Boolean get() = phase != Phase.ENDED && phase != Phase.LOST
    val canAccept: Boolean
        get() = (phase == Phase.OFFERED || phase == Phase.DECLINED) && (help != toldHelp || needsSomeone)

    /** Decides about the card and the alarm, so a signal alone never answers no. */
    val needsSomeone: Boolean get() = toldHelp == HelpState.NOBODY || toldHelp == HelpState.OUT_OF_CONTACT
}

/** Things that may deserve a sound or a card. The state flows carry everything else. */
sealed interface SosEvent {
    /** [alertKey] differs when the sender asks loudly again. Not [proven]: no pass, while passes are required. */
    data class Asked(val sosIdHex: String, val alertKey: String, val personKey: String?, val proven: Boolean = true) : SosEvent
    /** Someone was coming and no longer is. */
    data class NeedsHelpAgain(val sosIdHex: String, val proven: Boolean = true) : SosEvent
    data class ChatLine(val sosIdHex: String, val line: SosChatLine) : SosEvent
    data class HelperAccepted(val sosIdHex: String) : SosEvent
    data class HelperGone(val sosIdHex: String) : SosEvent
    data class Ended(val sosIdHex: String) : SosEvent
}

enum class AcceptResult { ACCEPTED, ALREADY_GOING_TO_SOMEONE, NOT_POSSIBLE }

/** A phone heard over the radio. All of it is a hint that anyone could fake. */
data class NearbyPhone(
    val shortIdHex: String,
    /** Null until it has been heard often enough. */
    val signalDbm: Int?,
    val receiving: SosReceiving,
    val sosOpen: Boolean = false,
    val help: HelpState = HelpState.NOBODY,
    /** When its last connection ended without ever saying who it is, on the clock of [DtnClock.elapsedMs]. Null after a proper one. */
    val silentAtMs: Long? = null,
)

/** What this phone tells everyone in range about its own SOS. */
data class SosSignal(val open: Boolean, val help: HelpState, val startedAtMs: Long) {
    companion object { val NONE = SosSignal(false, HelpState.NOBODY, 0) }
}

/** The only things the SOS engine needs from Bluetooth. It works with none of them present. */
interface SosRadio {
    fun nearby(): List<NearbyPhone>
    fun sessions(): List<SessionHandle>

    /** By short ID: phones to connect to first, and phones whose connection must never make room for another. */
    fun setNeeds(connectTo: Set<String>, keep: Set<String>)

    object Silent : SosRadio {
        override fun nearby() = emptyList<NearbyPhone>()
        override fun sessions() = emptyList<SessionHandle>()
        override fun setNeeds(connectTo: Set<String>, keep: Set<String>) = Unit
    }
}

/** Everything about one SOS that must survive a restart of the app or the phone. */
class SavedSos(
    val sosIdHex: String,
    val mine: Boolean,
    val publicKey: ByteArray,
    /** Only for an own SOS that is still open. Forgotten the moment it ends. */
    val signingSeed: ByteArray?,
    /** Proof that the SOS ended, kept to tell phones that were away at the time. */
    val cancelSignature: ByteArray?,
    val personKey: String?,
    val words: SosWords,
    val startedWallMs: Long,
    val endedWallMs: Long?,
    val phase: String,
    val arrived: Boolean,
    val verified: Boolean,
    /** Shared by the sender and the helper, so that they find each other again after a restart. */
    val resumeSecret: ByteArray?,
    val lines: List<SosChatLine>,
    /** Own SOS: the first of my lines the present helper may see, and the next line expected from them. */
    val chatFrom: Long = 0,
    val expected: Long = 0,
)

/** There is deliberately no way to change or remove a line. */
interface SosStore {
    fun load(): List<SavedSos>
    /** Saves everything except the lines. */
    fun save(sos: SavedSos)
    fun addLine(sosIdHex: String, line: SosChatLine)
    /** Forgets a finished SOS. The store must refuse if it has any chat lines. */
    fun forgetWithoutChat(sosIdHex: String)

    object None : SosStore {
        override fun load() = emptyList<SavedSos>()
        override fun save(sos: SavedSos) = Unit
        override fun addLine(sosIdHex: String, line: SosChatLine) = Unit
        override fun forgetWithoutChat(sosIdHex: String) = Unit
    }
}
