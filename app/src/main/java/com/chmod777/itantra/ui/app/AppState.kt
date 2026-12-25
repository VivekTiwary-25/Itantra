package com.chmod777.itantra.ui.app

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.sos.AcceptResult
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.chmod777.itantra.DATE_FORMAT
import com.chmod777.itantra.Message
import com.chmod777.itantra.MessageDeliveryState
import com.chmod777.itantra.MessageDirection
import com.chmod777.itantra.MessageListSaver
import com.chmod777.itantra.PcmRecorder
import com.chmod777.itantra.TIME_FORMAT
import com.chmod777.itantra.WAV_HEADER_SIZE
import com.chmod777.itantra.failureMessage
import com.chmod777.itantra.legacyAcknowledgedState
import com.chmod777.itantra.matchesAcknowledgement
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.IdentityCapsuleV1
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.network.RecipientOption
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.rules.TextLanguage
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.OutgoingSosState
import com.chmod777.itantra.sos.SosManager
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.toMessageDeliveryState
import com.chmod777.itantra.transport.BluetoothPermissions
import com.chmod777.itantra.transport.BluetoothRfcommTransport
import com.chmod777.itantra.transport.PairedBluetoothDevice
import com.chmod777.itantra.transport.RfcommConnectionState
import com.chmod777.itantra.transport.SendMessageResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import speech.SpeechEngine
import java.io.File
import java.time.LocalDateTime

/**
 * Everything the screens need from the engine, in one place.
 *
 * The screens above this are pure UI: they read values and call the functions here, and never
 * touch [ItantraNetwork], the recorder or the transport themselves. That is what lets each screen
 * be replaced one at a time without disturbing the parts that are physically proven.
 *
 * Nothing in here changes how the engine behaves; it was lifted out of MainActivity unchanged.
 */
internal class AppState(
    private val context: Context,
    private val scope: CoroutineScope,
    val transport: BluetoothRfcommTransport,
    val messages: SnapshotStateList<Message>,
    private val requestBluetoothPermissions: () -> Unit,
    private val requestMicPermission: () -> Unit,
    useLegacyTransportState: MutableState<Boolean>,
    selectedRecipientHexState: MutableState<String?>,
    draftState: MutableState<String>,
    draftLanguageCodeState: MutableState<String>,
    selectedLanguageCodeState: MutableState<String>,
    sendErrorState: MutableState<String?>,
) {
    /** The v1 BLE/DTN stack is the default. Legacy RFCOMM relays in plaintext and its ACK
     *  proves only the next hop, so it stays opt-in. */
    var useLegacyTransport by useLegacyTransportState
    var selectedRecipientHex by selectedRecipientHexState
    var draft by draftState
    var draftLanguageCode by draftLanguageCodeState
    private var languageState by selectedLanguageCodeState
    /** Remembered for good: nobody wants to choose their language again after a restart. */
    var selectedLanguageCode: String
        get() = languageState
        set(value) {
            languageState = value
            runCatching { permissionPrefs.edit().putString(KEY_LANGUAGE, value).apply() }
        }
    var sendError by sendErrorState

    // Owned by the process, so a recreated screen finds the same engine, the same recorder and
    // any take still being decoded. See CaptureSession for the crash that forced this.
    val speech: SpeechEngine get() = CaptureSession.speech
    val recordingFile: File get() = CaptureSession.recordingFile

    var recipients by mutableStateOf(emptyList<RecipientOption>())
        private set
    var transportState by mutableStateOf<RfcommConnectionState>(RfcommConnectionState.Idle)
        private set
    var pairedDevices by mutableStateOf(emptyList<PairedBluetoothDevice>())
        private set
    val isTranscribing: Boolean get() = CaptureSession.isTranscribing

    /** The take just finished, waiting to be applied by whatever screen is on top. */
    val pendingTranscript: Transcript? get() = CaptureSession.pending

    var isSending by mutableStateOf(false)
        private set

    /**
     * Counts messages that actually reached the queue. The composer watches it rather than being
     * told "sent": a failure must leave the draft where it is, so nothing but a real queue write
     * is allowed to trigger the send animation and the trip back Home.
     */
    var sentCount by mutableStateOf(0)
        private set

    /** What went wrong with the last capture, or null. Home and Hands-free both read this. */
    var captureError: CaptureError?
        get() = CaptureSession.captureError
        private set(value) { CaptureSession.captureError = value }

    /** Set while a permission prompt is open, so a granted result can start what was asked for. */
    private var askedForBluetooth = false

    /**
     * Whether the system has ever been shown the microphone dialog for this install. Android
     * only reports "denied for good" indirectly: once the permission has been asked and the
     * system no longer wants a rationale shown, asking again puts no dialog on screen at all —
     * which is precisely the silent nothing the user was getting.
     */
    private val permissionPrefs = context.getSharedPreferences("ui_permissions", Context.MODE_PRIVATE)
    private var micEverAsked: Boolean
        get() = runCatching { permissionPrefs.getBoolean(KEY_MIC_ASKED, false) }.getOrDefault(false)
        set(value) { runCatching { permissionPrefs.edit().putBoolean(KEY_MIC_ASKED, value).apply() } }

    private val canAskForMic: Boolean
        get() {
            if (!micEverAsked) return true
            val activity = context.findActivity() ?: return false
            return ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        }

    fun dismissCaptureError() { CaptureSession.captureError = null }

    /**
     * Whether the four intro cards have been through once. Kept beside the permission flag
     * rather than in the engine: it is a fact about this screen, not about the mesh.
     */
    var onboardingSeen by mutableStateOf(
        runCatching { permissionPrefs.getBoolean(KEY_ONBOARDED, false) }.getOrDefault(false)
    )
        private set

    fun markOnboardingSeen() {
        onboardingSeen = true
        runCatching { permissionPrefs.edit().putBoolean(KEY_ONBOARDED, true).apply() }
    }

    val unreadCount: Int
        get() = messages.count { it.direction == MessageDirection.RECEIVED && !it.isRead }

    // ---- microphone ------------------------------------------------------------------

    val micGranted: Boolean
        get() = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * Returns false when nothing is being recorded, and the caller must not animate as if it
     * were. The first refusal asks the system once; after that it sets [CaptureError.MIC_BLOCKED],
     * because Android stops showing the dialog and only the app's settings page can undo it.
     *
     * The WAV is emptied on the way out of the failing path. Without that, the next Done would
     * transcribe whatever the *last* successful take left on disk and present it as something
     * just spoken — which is how a denied microphone looked like a working one.
     */
    fun startRecording(): Boolean {
        if (!requestCapture()) {
            discardRecording()
            return false
        }
        CaptureSession.startRecording()
        return true
    }

    /**
     * Whether a capture may begin at all, asking for the microphone the first time and setting
     * [CaptureError.MIC_BLOCKED] after that. Hands-free calls this before opening, so it cannot
     * sit there animating at a microphone it was never given.
     */
    fun requestCapture(): Boolean {
        if (micGranted) {
            captureError = null
            return true
        }
        if (canAskForMic) {
            micEverAsked = true
            requestMicPermission()
        } else {
            captureError = CaptureError.MIC_BLOCKED
        }
        return false
    }

    /** Called from the permission result so a refusal is visible rather than silent. */
    internal fun onMicPermissionResult(granted: Boolean) {
        captureError = if (granted) null else CaptureError.MIC_BLOCKED
    }

    private fun discardRecording() = CaptureSession.discardRecording()

    fun stopRecording() = CaptureSession.stopRecording()

    /**
     * Shared by PTT-release and Hands-free Done. The work runs in the session, outside this
     * composition, so a rotation cannot cancel it or free the recognizer underneath it. The
     * result arrives in [pendingTranscript] and is applied by [applyTranscript].
     */
    fun startTranscription(source: String) {
        CaptureSession.transcribe(source = source, languageCode = selectedLanguageCode, micGranted = micGranted)
    }

    /**
     * Moves a finished take into the draft. Called by the navigation once, whichever screen is
     * on top by then — which may not be the one the take started on.
     */
    fun applyTranscript(transcript: Transcript) {
        draft = transcript.text
        draftLanguageCode = transcript.languageCode
        sendError = null
        recipients = ItantraNetwork.recipients()
    }

    fun takePendingTranscript(): Transcript? = CaptureSession.takePending()

    // ---- composing and sending -------------------------------------------------------

    /** Opens an empty draft; refreshes the trusted contacts the picker offers. */
    fun beginTypedMessage() {
        draft = ""
        draftLanguageCode = selectedLanguageCode
        sendError = null
        recipients = ItantraNetwork.recipients()
    }

    fun discardDraft() {
        draft = ""
        sendError = null
    }

    /** Told about every message that reached the queue, so that Logs shows it at once. */
    var onMessageQueued: (() -> Unit)? = null

    /** [onSent] runs only when the message actually left; a failure sets [sendError] instead. */
    fun sendMessage(text: String, onSent: () -> Unit) {
        draftLanguageCode = TextLanguage.of(text, draftLanguageCode)
        if (!useLegacyTransport) {
            val recipient = recipients.firstOrNull { it.nodeIdHex == selectedRecipientHex }
            if (recipient == null) {
                sendError = "Choose a trusted contact. Unknown people cannot be addressed; use SOS instead."
                return
            }
            ItantraNetwork.queueTrustedMessage(recipient.nodeIdHex, text, draftLanguageCode)
                .onSuccess { bundleIdHex ->
                    onMessageQueued?.invoke()
                    sentCount++
                    val now = LocalDateTime.now()
                    messages.add(
                        Message(
                            text = text,
                            date = now.format(DATE_FORMAT),
                            timestamp = now.format(TIME_FORMAT),
                            direction = MessageDirection.SENT,
                            isRead = true,
                            languageCode = draftLanguageCode,
                            deliveryState = MessageDeliveryState.QUEUED,
                            networkBundleId = bundleIdHex,
                            peerName = recipient.name,
                        )
                    )
                    draft = ""
                    draftLanguageCode = "en"
                    onSent()
                }
                .onFailure { sendError = it.message ?: "Could not queue the message." }
            return
        }
        isSending = true
        sendError = null
        transport.sendMessage(text, draftLanguageCode) { result ->
            val failure = result.failureMessage()
            if (failure != null) {
                if (result is SendMessageResult.Error) Log.e("ITANTRA_TRANSPORT", result.message)
                sendError = failure
                isSending = false
                return@sendMessage
            }
            result as SendMessageResult.Sent
            val now = LocalDateTime.now()
            messages.add(
                Message(
                    text = text,
                    date = now.format(DATE_FORMAT),
                    timestamp = now.format(TIME_FORMAT),
                    direction = MessageDirection.SENT,
                    isRead = true,
                    languageCode = draftLanguageCode,
                    transportMessageId = result.message.messageId,
                    deliveryState = MessageDeliveryState.LEGACY_SENT,
                )
            )
            draft = ""
            draftLanguageCode = "en"
            isSending = false
            sentCount++
            onSent()
        }
    }

    /** There is no recording of a message, only its text, so replay speaks it again. */
    fun speakAgain(text: String, languageCode: String) = AlertCenter.playOnce(text, languageCode)

    /** The contact sheet calls this after a contact is added, so the new one shows up at once. */
    fun refreshRecipients() {
        recipients = runCatching { ItantraNetwork.recipients() }.getOrDefault(recipients)
    }

    // ---- SOS -------------------------------------------------------------------------

    var sosDraft by mutableStateOf("")

    /** What the sender has typed or said about their own SOS so far. */
    var sosWords by mutableStateOf("")

    private val sos: SosManager get() = NetworkingRuntime.sos

    /** It is out the moment the button is full, also when Bluetooth has to come on first. */
    fun startSos() {
        sosWords = ""
        sosDraft = ""
        sos.startSos(null, selectedLanguageCode)
        ItantraNetwork.setOn(true)
    }

    fun saySos(text: String, category: SosCategory?) = sos.say(text, TextLanguage.of(text, selectedLanguageCode), category)
    fun askLoudlyAgain() = sos.askLoudlyAgain()
    fun cancelSos() = sos.cancelSos()
    fun markHelperHere() = sos.markHelperHere()
    fun stillGoing(sosIdHex: String) = sos.stillGoing(sosIdHex)

    /** The helper steps back. The SOS itself goes on and others are asked. */
    fun cannotGo(sosIdHex: String) = sos.cannotGo(sosIdHex)
    fun declineSos(sosIdHex: String) = sos.decline(sosIdHex)

    /** Returns why it was not possible, or null. */
    fun acceptSos(sosIdHex: String): String? = when (sos.accept(sosIdHex)) {
        AcceptResult.ACCEPTED -> null
        AcceptResult.ALREADY_GOING_TO_SOMEONE -> "You are already on the way to someone. Tell them you can't go before you accept this one."
        AcceptResult.NOT_POSSIBLE -> "This person has help now, or has ended their SOS."
    }

    /** Only ever called from a tap on CODES MATCH IN PERSON. */
    fun markSosVerified(sosIdHex: String) = sos.markNearbyVerified(sosIdHex)

    fun sendSosChat(sosIdHex: String) {
        val text = sosDraft.trim()
        if (sos.sendChat(sosIdHex, text, TextLanguage.of(text, selectedLanguageCode))) sosDraft = ""
    }

    // ---- trust: adding, naming and removing contacts ---------------------------------

    /**
     * A scanned code that has verified its own signature but has NOT been trusted.
     *
     * It is deliberately not saveable. If the activity is recreated half way through the flow
     * the capsule is gone and the user starts again, which is the right side to fail on: the
     * whole point of the fingerprint step is that a person compared two screens, and nothing
     * carried across a restart can show that they did.
     */
    var pendingCapsule by mutableStateOf<IdentityCapsuleV1?>(null)
        private set

    /** Set only by [confirmFingerprint], which is only called by a tap on THESE MATCH. */
    var fingerprintConfirmed by mutableStateOf(false)
        private set

    /** Why the last scan was refused, in the words the user sees. */
    var contactError by mutableStateOf<String?>(null)

    var contacts by mutableStateOf(emptyList<TrustedContact>())
        private set

    val selfIdentity: LocalIdentity? get() = NetworkingRuntime.identity.value
    val selfName: String get() = selfIdentity?.displayNameHint.orEmpty()
    val selfFingerprint: String get() = selfIdentity?.fingerprint.orEmpty()

    /** The ITANTRA1: code behind this phone's QR, or empty before the identity is loaded. */
    val selfContactCode: String
        get() = selfIdentity?.let { runCatching { ContactQrCodec.encode(it.signedCapsule()) }.getOrNull() }.orEmpty()

    fun refreshContacts() {
        contacts = runCatching { NetworkingRuntime.database.all() }.getOrDefault(contacts)
        refreshRecipients()
    }

    fun renameSelf(name: String) {
        val trimmed = name.trim().take(32)
        if (trimmed.isEmpty()) return
        NetworkingRuntime.renameSelf(trimmed)
    }

    fun setReceiving(choice: SosReceiving) = NetworkingRuntime.setReceiving(choice)

    /**
     * Takes the payload of a scanned QR. Verifies the capsule's own signature and refuses this
     * phone's own code; everything else is left for the person to decide by comparing
     * fingerprints. Returns true when there is something to compare.
     */
    fun onContactScanned(payload: String): Boolean {
        clearPendingContact()
        val capsule = try {
            ContactQrCodec.decodeAndVerify(payload)
        } catch (e: Throwable) {
            contactError = "That code could not be read. ${e.message.orEmpty()}".trim()
            return false
        }
        val ownNodeId = selfIdentity?.nodeId
        if (ownNodeId == null) {
            // contentEquals(null) is false, so without this an unknown identity would let the
            // phone trust its own code. Refusing is the only safe reading of "I don't know who
            // I am yet".
            contactError = "This phone has no identity yet. Open it again in a moment."
            return false
        }
        if (capsule.nodeId.contentEquals(ownNodeId)) {
            contactError = "That is this phone's own code."
            return false
        }
        pendingCapsule = capsule
        return true
    }

    /** The one place the fingerprint comparison is recorded, and only a real tap calls it. */
    fun confirmFingerprint() {
        if (pendingCapsule != null) fingerprintConfirmed = true
    }

    fun clearPendingContact() {
        pendingCapsule = null
        fingerprintConfirmed = false
    }

    /**
     * Writes the contact. Refuses unless a capsule is pending *and* its fingerprint was
     * confirmed, so no path that skips the comparison can reach the database. Returns false
     * when it refused; the caller must not navigate as though it had saved.
     */
    fun saveTrustedContact(localName: String): Boolean {
        val capsule = pendingCapsule
        if (!mayPersistScannedContact(capsule, fingerprintConfirmed) || capsule == null) {
            contactError = "Nothing was saved: the codes were never compared."
            clearPendingContact()
            return false
        }
        val saved = runCatching {
            NetworkingRuntime.database.upsert(
                TrustedContact.fromVerifiedCapsule(capsule, safeContactName(localName), System.currentTimeMillis())
            )
        }.getOrDefault(false)
        clearPendingContact()
        if (!saved) {
            contactError = "That contact could not be saved. Nothing was written."
            return false
        }
        refreshContacts()
        return true
    }

    fun renameContact(contact: TrustedContact, name: String) {
        val trimmed = safeContactName(name)
        if (trimmed.isEmpty()) return
        runCatching { NetworkingRuntime.database.rename(contact.nodeId, trimmed) }
        refreshContacts()
    }

    fun removeContact(contact: TrustedContact) {
        runCatching { NetworkingRuntime.database.remove(contact.nodeId) }
        // A message addressed to someone who has just been removed must not keep their slot.
        if (selectedRecipientHex == contact.nodeId.toHex()) selectedRecipientHex = null
        refreshContacts()
    }

    init {
        // A recreated screen starts with an empty contact list, and a remembered recipient that
        // matches nothing in it reads as "Select trusted contact" -- the draft kept its person
        // but the composer could not show who. Both are a handful of rows, read once here, after
        // every property above exists.
        refreshContacts()
    }

    fun markRead(index: Int) {
        val message = messages[index]
        if (message.direction == MessageDirection.RECEIVED && !message.isRead) {
            messages[index] = message.copy(isRead = true)
        }
    }

    // ---- radio -----------------------------------------------------------------------

    /** Does whatever is missing for the radio to run: the user's own switch, the permission, or Bluetooth. */
    fun fixRadio() {
        ItantraNetwork.setOn(true)
        when (ItantraNetwork.radioStatus.value) {
            RadioStatus.NEEDS_PERMISSION -> {
                // Asked before without success: Android may not show its question again.
                if (askedForBluetooth) openAppSettings(context) else requestBluetoothPermissions()
                askedForBluetooth = true
            }
            RadioStatus.WAITING_FOR_BLUETOOTH -> runCatching {
                context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            else -> Unit
        }
    }

    fun turnOn(on: Boolean) = ItantraNetwork.setOn(on)

    fun listenForBluetooth() = transport.listen { transportState = it }

    fun connectTo(address: String) = transport.connect(address) { transportState = it }

    /** Called from the permission result; finishes whatever the prompt was opened for. */
    internal fun onBluetoothPermissionResult() {
        if (BluetoothPermissions.areGranted(context)) {
            if (useLegacyTransport) {
                pairedDevices = BluetoothPermissions.pairedDevices(context)
                listenForBluetooth()
            }
        }
        ItantraNetwork.refresh()
    }

    internal fun refreshPairedDevices() {
        pairedDevices = BluetoothPermissions.pairedDevices(context)
    }

    private companion object {
        const val KEY_MIC_ASKED = "mic_ever_asked"
        const val KEY_ONBOARDED = "onboarding_seen"
        const val KEY_LANGUAGE = "message_language"
    }
}

/**
 * The one predicate that decides whether a scanned contact may be written, pulled out so it can
 * be asserted in a unit test. [AppState] itself cannot be built in a JVM test — it wants a
 * Context, a scope and seven Compose states — so without this the most important rule in the
 * app was provable only by reading it.
 */
internal fun mayPersistScannedContact(capsule: IdentityCapsuleV1?, fingerprintConfirmed: Boolean): Boolean =
    capsule != null && fingerprintConfirmed

/**
 * A name from a scanned code is chosen by whoever made that code, and the capsule allows 64
 * bytes of anything that is valid UTF-8. The rest of the app caps names at 32, so without this
 * a scanned name was the one way to get a longer one in — along with newlines, which make a
 * contact row tall enough to forge a second line of interface, and bidirectional overrides,
 * which reverse how the row reads.
 *
 * Control characters and the bidi overrides go, runs of whitespace collapse, and the result is
 * cut to the same 32 characters as everywhere else.
 */
internal fun safeContactName(name: String): String = name
    .filterNot { it in BIDI_OVERRIDES }
    // A control character becomes a space rather than disappearing, so a name that tried to
    // break across two lines reads as the one run of words it really is.
    .map { if (it.code < 0x20 || it.code == 0x7F) ' ' else it }
    .joinToString("")
    .replace(WHITESPACE_RUN, " ")
    .trim()
    .take(32)

private val BIDI_OVERRIDES = charArrayOf(
    '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
    '\u2066', '\u2067', '\u2068', '\u2069',
).toSet()

private val WHITESPACE_RUN = Regex("\\s+")

/** LocalContext is usually the Activity, but it arrives wrapped often enough to be worth this. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Builds the [AppState] and starts every engine listener it needs. The saveable values stay
 * saveable, so a rotation still keeps the draft and the chosen language.
 */
@Composable
internal fun rememberAppState(): AppState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    CaptureSession.attach(context)
    val transport = remember { BluetoothRfcommTransport(context) }
    // The three placeholder rows are gone: Logs reads the database now, so a fake row would be a
    // lie about what the engine holds. This list survives only for the legacy screen behind the
    // debug long-press, which is deleted at the last step.
    val messages = rememberSaveable(saver = MessageListSaver) { mutableStateListOf<Message>() }

    val useLegacyTransport = rememberSaveable { mutableStateOf(false) }
    val selectedRecipientHex = rememberSaveable { mutableStateOf<String?>(null) }
    val draft = rememberSaveable { mutableStateOf("") }
    val draftLanguageCode = rememberSaveable { mutableStateOf("en") }
    val selectedLanguageCode = rememberSaveable {
        mutableStateOf(context.getSharedPreferences("ui_permissions", Context.MODE_PRIVATE).getString("message_language", null) ?: "en")
    }
    val sendError = rememberSaveable { mutableStateOf<String?>(null) }

    // The state needs the permission launcher and the launcher's result needs the state, so the
    // launcher reads it through a holder that is filled in the moment the state exists.
    val stateHolder = remember { mutableStateOf<AppState?>(null) }
    // Asked on the first hold of the orb rather than on launch, so the one line explaining why
    // it is needed is the orb the user has just pressed.
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> stateHolder.value?.onMicPermissionResult(granted) }
    val requestMicPermission = remember {
        { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO); Unit }
    }
    val requestBluetoothPermission = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { stateHolder.value?.onBluetoothPermissionResult() }

    val requestBluetoothPermissions = remember {
        {
            val permissions = BluetoothPermissions.requiredRuntimePermissions().toMutableList()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                permissions += Manifest.permission.POST_NOTIFICATIONS
            }
            requestBluetoothPermission.launch(permissions.toTypedArray())
        }
    }

    val state = remember {
        AppState(
            context = context,
            scope = scope,
            transport = transport,
            messages = messages,
            requestBluetoothPermissions = requestBluetoothPermissions,
            requestMicPermission = requestMicPermission,
            useLegacyTransportState = useLegacyTransport,
            selectedRecipientHexState = selectedRecipientHex,
            draftState = draft,
            draftLanguageCodeState = draftLanguageCode,
            selectedLanguageCodeState = selectedLanguageCode,
            sendErrorState = sendError,
        ).also { stateHolder.value = it }
    }

    DisposableEffect(transport) { onDispose { transport.close() } }
    // The recognizer is deliberately not released here. Releasing it from a composition is what
    // crashed the app: a rotation during a decode freed it while the decoder was inside it.

    LaunchedEffect(state.useLegacyTransport) {
        if (state.useLegacyTransport && BluetoothPermissions.areGranted(context)) {
            state.refreshPairedDevices()
            state.listenForBluetooth()
        }
    }

    LaunchedEffect(transport) {
        transport.onMessageReceived { received ->
            val text = received.message.text
            val languageCode = received.message.languageCode
            val now = LocalDateTime.now()
            messages.add(
                Message(
                    text = text,
                    date = now.format(DATE_FORMAT),
                    timestamp = now.format(TIME_FORMAT),
                    direction = MessageDirection.RECEIVED,
                    isRead = false,
                    languageCode = languageCode
                )
            )
            transport.sendAcknowledgement(received.message.messageId, received.sourcePeerAddress)
            AlertCenter.playOnce(text, languageCode)
        }
        transport.onAcknowledgementReceived { acknowledgedMessageId ->
            val index = messages.indexOfFirst {
                matchesAcknowledgement(it.transportMessageId, acknowledgedMessageId)
            }
            if (index >= 0) {
                messages[index] = messages[index].copy(deliveryState = legacyAcknowledgedState())
            }
        }
    }

    LaunchedEffect(Unit) {
        // Catch up on state changes that happened while this screen was not composed.
        val known = ItantraNetwork.currentStates()
        messages.forEachIndexed { index, message ->
            known[message.networkBundleId]?.let {
                messages[index] = message.copy(deliveryState = it.toMessageDeliveryState())
            }
        }
        ItantraNetwork.outgoingStateChanges.collect { (bundleIdHex, deliveryState) ->
            val index = messages.indexOfFirst { it.networkBundleId == bundleIdHex }
            if (index >= 0) {
                messages[index] = messages[index].copy(deliveryState = deliveryState.toMessageDeliveryState())
            }
        }
    }

    return state
}

/** The SOS this phone is asking for, or null. */
@Composable
internal fun rememberOutgoingSos(): OutgoingSosState? = NetworkingRuntime.sos.outgoing.collectAsState().value

/** SOS calls from other people that this phone knows of. */
@Composable
internal fun rememberIncomingSos(): List<IncomingSos> = NetworkingRuntime.sos.incomingOffers.collectAsState().value
