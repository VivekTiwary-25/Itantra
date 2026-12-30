package com.chmod777.itantra.ui.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SetupProgress
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.FullTestLog
import com.chmod777.itantra.service.SoundPlayer
import com.chmod777.itantra.service.Stopped
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.voice.LiveSession
import com.chmod777.itantra.service.NetworkingRuntime
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.chmod777.itantra.MainScreen
import com.chmod777.itantra.sos.IncomingSos.Phase as IncomingSosPhase
import com.chmod777.itantra.ui.lab.NetworkLabActivity

/**
 * In-memory back stack. A handful of screens, so no navigation library.
 *
 * Routes carry what the screen needs rather than an index into some shared state, so a screen
 * can be swapped out without touching the ones around it.
 */
sealed interface Route {
    data object Main : Route
    /** Talking live with someone, or calling them. */
    data object Live : Route
    data object NewMessage : Route
    data object Logs : Route

    /** By id, not by position: Logs is re-read from the database and rows move. */
    data class MessageDetail(val id: String) : Route

    /**
     * The pre-redesign main screen, kept only behind the debug long-press on the wordmark.
     * It is the one place the Legacy RFCOMM switch and the "Contacts & network" door into the
     * Net Lab still live; both get a permanent home before this route is deleted.
     */
    data object Settings : Route
    data object QrScan : Route

    /** This phone's code, and the people nearby. */
    data object AddPerson : Route
    data object Blocked : Route

    /** The SOS this phone is asking for: searching, then the conversation. */
    data object SosActive : Route

    /** SOS calls from other people. */
    data object IncomingSos : Route

    /** The conversation with one person this phone is helping. */
    data class HelpingSos(val sosIdHex: String) : Route

    /** Finished SOS conversations, and one of them to read. */
    data object SosHistory : Route
    data class SosPast(val sosIdHex: String) : Route

    /** What Android still has to allow. */
    data object Setup : Route
    data object Licences : Route
    data object Experimental : Route
    data object Advanced : Route

    data object ReportProblem : Route

    /** The four intro cards: once on a fresh install, and again from Settings on request. */
    data object Onboarding : Route

    data object LegacyMain : Route

    data class Contact(val nodeIdHex: String) : Route

    data class ContactSounds(val nodeIdHex: String) : Route
}

/**
 * Opens the panel that holds Wi-Fi and mobile data, so the fourth intro card can invite someone
 * to switch them off. It only opens it; the app never changes a radio setting itself.
 */
private fun openQuickSettings(context: android.content.Context) {
    val panel = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
    } else {
        Intent(Settings.ACTION_WIRELESS_SETTINGS)
    }
    runCatching { context.startActivity(panel.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
}

/**
 * The back stack has to survive the activity being recreated, or a rotation mid-sentence throws
 * the writer back to Home. Routes are written as short strings rather than made Parcelable: one
 * of them carries an id and the rest carry nothing, so a saver is less machinery than it looks.
 *
 * Anything unreadable restores as Home rather than throwing. A saved stack is not input to
 * trust anything with.
 */
private fun encodeRoute(route: Route): String = when (route) {
    Route.Main -> "main"
    Route.Live -> "live"
    Route.NewMessage -> "new"
    Route.Logs -> "logs"
    Route.LegacyMain -> "legacy"
    Route.Settings -> "settings"
    Route.QrScan -> "scan"
    Route.AddPerson -> "add"
    Route.Blocked -> "blocked"
    Route.SosHistory -> "soshistory"
    is Route.SosPast -> "sospast:" + route.sosIdHex
    Route.Setup -> "setup"
    Route.Licences -> "licences"
    Route.Experimental -> "experimental"
    Route.Advanced -> "advanced"
    Route.SosActive -> "sosactive"
    Route.IncomingSos -> "sosincoming"
    Route.ReportProblem -> "report"
    Route.Onboarding -> "intro"
    is Route.Contact -> "contact:" + route.nodeIdHex
    is Route.ContactSounds -> "sounds:" + route.nodeIdHex
    is Route.HelpingSos -> "helping:" + route.sosIdHex
    is Route.MessageDetail -> "detail:" + route.id
}

private fun decodeRoute(value: String): Route = when {
    value == "live" -> Route.Live
    value == "new" -> Route.NewMessage
    value == "logs" -> Route.Logs
    value == "legacy" -> Route.LegacyMain
    value == "settings" -> Route.Settings
    value == "scan" -> Route.QrScan
    value == "add" -> Route.AddPerson
    value == "blocked" -> Route.Blocked
    value == "soshistory" -> Route.SosHistory
    value.startsWith("sospast:") -> Route.SosPast(value.removePrefix("sospast:"))
    value == "setup" -> Route.Setup
    value == "licences" -> Route.Licences
    value == "experimental" -> Route.Experimental
    value == "advanced" -> Route.Advanced
    value == "sosactive" -> Route.SosActive
    value == "sosincoming" -> Route.IncomingSos
    value == "report" -> Route.ReportProblem
    value == "intro" -> Route.Onboarding
    value.startsWith("contact:") -> Route.Contact(value.removePrefix("contact:"))
    value.startsWith("sounds:") -> Route.ContactSounds(value.removePrefix("sounds:"))
    value.startsWith("helping:") -> Route.HelpingSos(value.removePrefix("helping:"))
    value.startsWith("detail:") -> Route.MessageDetail(value.removePrefix("detail:"))
    else -> Route.Main
}

private val RouteStackSaver: Saver<SnapshotStateList<Route>, Any> =
    listSaver<SnapshotStateList<Route>, String>(
        save = { stack -> stack.map(::encodeRoute) },
        restore = { saved ->
            mutableStateListOf<Route>().apply {
                addAll(saved.map(::decodeRoute))
                if (isEmpty()) add(Route.Main)
            }
        }
    )

@Composable
fun ITantraApp(modifier: Modifier = Modifier, opening: String? = null, onOpened: () -> Unit = {}) {
    val stack = rememberSaveable(saver = RouteStackSaver) { mutableStateListOf<Route>(Route.Main) }
    ITantraApp(stack = stack, modifier = modifier, opening = opening, onOpened = onOpened)
}

@Composable
fun ITantraApp(stack: SnapshotStateList<Route>, modifier: Modifier = Modifier, opening: String? = null, onOpened: () -> Unit = {}) {
    val context = LocalContext.current
    // No BuildConfig: the buildConfig feature is off and app/build.gradle.kts is shared with
    // the other lanes, so the debuggable flag is read off the running app instead.
    val isDebugBuild = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    val state = rememberAppState()
    val radio by ItantraNetwork.radioStatus.collectAsState()
    val store = rememberMessageStore()
    val receiving by NetworkingRuntime.receiving.collectAsState()
    val outgoingSos = rememberOutgoingSos()
    val people = NetworkingRuntime.people
    val requests by people.requests.collectAsState()
    val added by people.added.collectAsState()
    // Someone was added here or from the other side: the lists are read again, and the camera has done its job.
    LaunchedEffect(added) {
        state.refreshContacts()
        store.refresh()
        if (added != null && stack.last() == Route.QrScan) stack.removeAt(stack.lastIndex)
    }
    // On a fresh install the intro goes on top of Home rather than replacing it, so finishing
    // it is one pop and nothing else has to know it happened.
    LaunchedEffect(Unit) {
        if (!setupComplete(context) && Route.Setup !in stack) stack.add(Route.Setup)
        if (!state.onboardingSeen && Route.Onboarding !in stack) stack.add(Route.Onboarding)
    }
    val incomingSos = rememberIncomingSos()
    val live by LiveSession.state.collectAsState()
    val stopped by Stopped.gap.collectAsState()
    // Looked at again each time the app comes to the front, which is where the user changes it.
    var totalSilence by remember { mutableStateOf(false) }
    val setupMemory = remember { SetupMemory(context) }
    var setup by remember { mutableStateOf<SetupProgress?>(null) }
    fun lookAtSetup() {
        val progress = SetupProgress.of(setupSteps(context))
        val card = setupMemory.cardShows(progress)
        setup = progress.takeIf { !it.complete || card }
    }
    LaunchedEffect(stack.last() == Route.Main) { if (stack.last() == Route.Main) lookAtSetup() }

    // Shaking is for when something is wrong, not when something is happening: never while a
    // take is being recorded or decoded, and never during an SOS.
    val shakeEnabled = !state.isTranscribing &&
        outgoingSos == null &&
        incomingSos.none { it.phase == IncomingSosPhase.ACTIVE || it.phase == IncomingSosPhase.ACCEPTED_WAITING } &&
        stack.last() != Route.ReportProblem
    ShakeToReport(enabled = shakeEnabled) {
        if (stack.last() != Route.ReportProblem) stack.add(Route.ReportProblem)
    }

    LaunchedEffect(state, store) { state.onMessageQueued = { store.refresh() } }

    // MIC_BLOCKED is the only one with somewhere to send the user; the others just clear.
    fun captureErrorAction() {
        if (state.captureError == CaptureError.MIC_BLOCKED) {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        state.dismissCaptureError()
    }

    // Leaving a screen on purpose answers the error that was on it, so it does not sit there
    // for the rest of the session. A pop does not clear it: that is how Hands-free hands the
    // "nothing heard" strip back to Home.
    // A take that finished while the screen was being recreated is still waiting in the session.
    // Whichever composition is alive now picks it up, which is why the transcript is not lost
    // when the phone is rotated at the moment the recognizer returns.
    LaunchedEffect(state.pendingTranscript) {
        val transcript = state.takePendingTranscript() ?: return@LaunchedEffect
        // Words for an SOS go where they were spoken, and never into an ordinary message.
        if (transcript.source == SOS_WORDS) {
            state.sosWords = listOf(state.sosWords, transcript.text).filter { it.isNotBlank() }.joinToString(" ")
            return@LaunchedEffect
        }
        if (transcript.source == SOS_CHAT) {
            state.sosDraft = listOf(state.sosDraft, transcript.text).filter { it.isNotBlank() }.joinToString(" ")
            return@LaunchedEffect
        }
        state.applyTranscript(transcript)
        if (stack.last() != Route.NewMessage) {
            state.dismissCaptureError()
            stack.add(Route.NewMessage)
        }
    }

    // Held here rather than in AppState: a name being typed on a card is not something the
    // engine should see until the card is finished.
    var introName by rememberSaveable { mutableStateOf("") }

    fun push(route: Route) {
        state.dismissCaptureError()
        stack.add(route)
    }
    fun pop() {
        if (stack.last() == Route.QrScan) people.stopScan()
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }
    fun personName(hex: String) = state.contacts.firstOrNull { it.nodeId.toHex() == hex }?.localName ?: "Someone"
    fun callLive(person: String) {
        if (state.callLive(person)) push(Route.Live)
    }
    fun resetToMain() {
        state.dismissCaptureError()
        stack.clear()
        stack.add(Route.Main)
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    // A tapped notification. The place is put on top of Home, so that Back goes somewhere known.
    LaunchedEffect(opening) {
        val where = opening ?: return@LaunchedEffect
        onOpened()
        val route = when {
            where == AlertCenter.OPEN_SOS_LIST -> Route.IncomingSos
            where == AlertCenter.OPEN_OWN_SOS -> Route.SosActive
            where == AlertCenter.OPEN_LOGS -> Route.Logs
            where == AlertCenter.OPEN_REQUESTS -> Route.AddPerson
            where == AlertCenter.OPEN_LIVE -> Route.Live
            where == AlertCenter.OPEN_LIVE_JOIN -> {
                state.joinLive()
                Route.Live
            }
            where.startsWith(AlertCenter.OPEN_HELPING) -> Route.HelpingSos(where.removePrefix(AlertCenter.OPEN_HELPING))
            where.startsWith(AlertCenter.OPEN_PERSON) -> {
                store.refresh()
                store.messages.firstOrNull { it.peerNodeIdHex == where.removePrefix(AlertCenter.OPEN_PERSON) }?.let { Route.MessageDetail(it.id) } ?: Route.Logs
            }
            else -> return@LaunchedEffect
        }
        if (stack.last() != route) {
            resetToMain()
            stack.add(route)
        }
    }

    // What is on the screen needs no card and no sound.
    val here = when (val route = stack.last()) {
        Route.IncomingSos -> AlertCenter.OnScreen.SosList
        Route.AddPerson -> AlertCenter.OnScreen.Requests
        Route.SosActive -> outgoingSos?.let { AlertCenter.OnScreen.SosChat(it.sosIdHex) }
        is Route.HelpingSos -> AlertCenter.OnScreen.SosChat(route.sosIdHex)
        is Route.MessageDetail -> store.messages.firstOrNull { it.id == route.id }?.peerNodeIdHex?.let { AlertCenter.OnScreen.Person(it) }
        else -> null
    }
    val lifecycle = (context.findActivity() as? ComponentActivity)?.lifecycle
    DisposableEffect(here, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AlertCenter.onScreen = here
                totalSilence = SoundPlayer.totalSilence(context) && AlertCenter.wantsAlarms()
                lookAtSetup()
            }
            if (event == Lifecycle.Event.ON_PAUSE) AlertCenter.onScreen = null
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    /** Holding a microphone on an SOS screen. The words come back through the same recognizer. */
    var listening by remember { mutableStateOf(false) }
    val startListening = { listening = state.startRecording() }
    fun stopListening(source: String, heldMs: Long) {
        if (!listening) return
        listening = false
        state.stopRecording()
        if (heldMs >= MIN_HOLD_MS) state.startTranscription(source)
    }

    // The phone vibrates when the microphone really hears, on every hold button alike.
    val view = LocalView.current
    LaunchedEffect(CaptureSession.hearing) { if (CaptureSession.hearing) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }

    // The one screen still coming from LegacyScreens.kt never applied window insets of its own:
    // it leaned on the Scaffold that MainActivity no longer has. Every new screen handles its
    // own, which is why only this one is wrapped.
    val legacyInsets = modifier.statusBarsPadding().navigationBarsPadding()

    // Every place on the stack keeps its scroll position until it is left for good.
    val places = rememberSaveableStateHolder()
    val open = stack.mapIndexed { depth, route -> "$depth:${encodeRoute(route)}" }
    val before = remember { mutableSetOf<String>() }
    SideEffect {
        (before - open.toSet()).forEach(places::removeState)
        before.clear()
        before += open
    }

    SwipeBack(enabled = stack.size > 1, modifier = Modifier.fillMaxSize().background(Color(0xFF07111C))) {
        places.SaveableStateProvider(open.last()) {
        when (val route = stack.last()) {
            Route.Main -> HomeScreen(
                languageCode = state.selectedLanguageCode,
                unreadCount = store.unreadCount,
                isTranscribing = state.isTranscribing,
                radio = radio,
                onLanguageSelected = { state.selectedLanguageCode = it },
                onStartRecording = state::startRecording,
                onStopRecording = state::stopRecording,
                onPttReleased = { state.startTranscription("PTT") },
                // Checked here rather than inside the screen: with no microphone there is
                // nothing for Hands-free to do but pulse at the user.
                onHandsFree = {
                    if (state.requestCapture()) {
                        state.beginTypedMessage()
                        state.dictate()
                        push(Route.NewMessage)
                    }
                },
                onWrite = {
                    state.beginTypedMessage()
                    push(Route.NewMessage)
                },
                onLogs = { push(Route.Logs) },
                onFixRadio = state::fixRadio,
                onSettings = {
                    state.refreshContacts()
                    push(Route.Settings)
                },
                onSendSos = {
                    state.startSos()
                    push(Route.SosActive)
                },
                onOpenOwnSos = { push(Route.SosActive) },
                sosInProgress = outgoingSos != null,
                incomingSosCount = incomingSos.count { it.isOpen && it.phase != IncomingSosPhase.DECLINED },
                onOpenIncomingSos = { push(Route.IncomingSos) },
                requestCount = requests.size,
                onOpenRequests = { push(Route.AddPerson) },
                liveLine = when (val now = live) {
                    is LiveState.Open -> "Live with ${personName(now.person)}"
                    is LiveState.Calling -> "Calling ${personName(now.person)}"
                    else -> null
                },
                onOpenLive = { push(Route.Live) },
                totalSilence = totalSilence,
                stoppedLine = stopped?.let { gap ->
                    val clock = android.text.format.DateFormat.getTimeFormat(context)
                    val dayed = if (android.text.format.DateUtils.isToday(gap.fromMs)) clock.format(gap.fromMs) else android.text.format.DateUtils.formatDateTime(context, gap.fromMs, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
                    "This phone stopped iTantra in the background. Nothing could reach you from $dayed until ${clock.format(gap.untilMs)}."
                },
                setup = setup,
                onSetup = { push(Route.Setup) },
                onSetupDoneSeen = { setupMemory.cardSeen(); if (setup?.complete == true) setup = null },
                onFixStopped = { Stopped.seen(); push(Route.Setup) },
                onStoppedSeen = Stopped::seen,
                onDeveloper = if (isDebugBuild) ({ push(Route.LegacyMain) }) else null,
                captureError = state.captureError,
                onCaptureErrorAction = ::captureErrorAction,
                modifier = modifier
            )

            Route.LegacyMain -> MainScreen(
                unreadCount = state.unreadCount,
                recordingFile = state.recordingFile,
                onStartRecording = state::startRecording,
                onStopRecording = state::stopRecording,
                onOpenHandsFree = {
                    state.beginTypedMessage()
                    state.dictate()
                    push(Route.NewMessage)
                },
                onOpenText = {
                    state.beginTypedMessage()
                    push(Route.NewMessage)
                },
                onOpenLogs = { push(Route.Logs) },
                onPttReleased = { state.startTranscription("PTT") },
                selectedLanguageCode = state.selectedLanguageCode,
                onLanguageChange = { state.selectedLanguageCode = it },
                isTranscribing = state.isTranscribing,
                speech = state.speech,
                transportState = state.transportState,
                pairedDevices = state.pairedDevices,
                onConnect = state::connectTo,
                onListen = state::listenForBluetooth,
                onOpenNetwork = { context.startActivity(Intent(context, NetworkLabActivity::class.java)) },
                useLegacyTransport = state.useLegacyTransport,
                onLegacyTransportChange = { state.useLegacyTransport = it },
                modifier = legacyInsets
            )

            Route.Settings -> SettingsScreen(
                selfName = state.selfName,
                contacts = state.contacts,
                on = radio != RadioStatus.OFF_BY_USER,
                onTurnOn = state::turnOn,
                receiving = receiving,
                onReceivingChange = state::setReceiving,
                onSetup = { push(Route.Setup) },
                onLicences = { push(Route.Licences) },
                onExperimental = { push(Route.Experimental) },
                onSosHistory = { push(Route.SosHistory) },
                onRenameSelf = state::renameSelf,
                onAddContact = { push(Route.AddPerson) },
                onContact = { push(Route.Contact(it.nodeId.toHex())) },
                blockedCount = NetworkingRuntime.database.blocked().size,
                onBlocked = { push(Route.Blocked) },
                onBack = ::pop,
                onReportProblem = { push(Route.ReportProblem) },
                onShowIntro = { push(Route.Onboarding) },
                onDeveloper = if (isDebugBuild) ({ push(Route.LegacyMain) }) else null,
                modifier = modifier
            )

            Route.Experimental -> ExperimentalScreen(state.contacts, onBack = ::pop, modifier = modifier, onAdvanced = { push(Route.Advanced) })
            Route.Advanced -> AdvancedScreen(onBack = ::pop, modifier = modifier)

            is Route.Contact -> {
                val contact = state.contacts.firstOrNull { it.nodeId.toHex() == route.nodeIdHex }
                if (contact == null) {
                    // Deleted or blocked, here or somewhere else.
                    LaunchedEffect(route) { pop() }
                } else {
                    ContactPage(
                        contact = contact,
                        sounds = AlertCenter.settings.forContact(route.nodeIdHex),
                        onRename = { state.renameContact(contact, it) },
                        onMessage = {
                            state.beginTypedMessage()
                            state.selectedRecipientHex = route.nodeIdHex
                            push(Route.NewMessage)
                        },
                        onCall = { callLive(route.nodeIdHex) },
                        onSounds = { push(Route.ContactSounds(route.nodeIdHex)) },
                        onBlock = { alsoSos -> state.blockContact(contact, alsoSos) },
                        onDelete = { state.removeContact(contact) },
                        onBack = ::pop,
                        modifier = modifier
                    )
                }
            }

            is Route.ContactSounds -> {
                var sounds by remember(route) { mutableStateOf(AlertCenter.settings.forContact(route.nodeIdHex)) }
                ContactSoundPage(
                    name = personName(route.nodeIdHex),
                    settings = sounds,
                    onChange = {
                        sounds = it
                        AlertCenter.settings.setForContact(route.nodeIdHex, it)
                    },
                    onPreview = { AlertCenter.preview(it, state.selectedLanguageCode) },
                    onLeave = AlertCenter::stopPreview,
                    onBack = ::pop,
                    modifier = modifier
                )
            }

            Route.Onboarding -> OnboardingFlow(
                initialName = state.selfName,
                onNameChange = { introName = it },
                onAddContact = {
                    state.markOnboardingSeen()
                    introName.takeIf { it.isNotBlank() }?.let(state::renameSelf)
                    resetToMain()
                    stack.add(Route.AddPerson)
                },
                onOpenQuickSettings = { openQuickSettings(context) },
                onFinish = {
                    state.markOnboardingSeen()
                    introName.takeIf { it.isNotBlank() }?.let(state::renameSelf)
                    pop()
                },
                modifier = modifier
            )

            Route.ReportProblem -> {
                // Collected fresh each time the screen opens, so what is shown is what is sent.
                val report = remember { collectProblemReport(context, state.selectedLanguageCode) }
                ProblemReportScreen(
                    report = report,
                    onShare = { description -> shareProblemReport(context, report.asText(description)) },
                    onFullLog = {
                        runCatching {
                            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FullTestLog.write(context) }
                            FullTestLog.share(context, file)
                        }.isSuccess
                    },
                    onBack = ::pop,
                    modifier = modifier
                )
            }

            Route.Licences -> LicencesScreen(onBack = ::pop, modifier = modifier)
            Route.Setup -> SetupScreen(onDone = ::pop, modifier = modifier)

            Route.SosActive -> {
                val sos = outgoingSos
                if (sos == null) {
                    LaunchedEffect(Unit) { resetToMain() }
                } else if (!sos.hasHelper) {
                    SosAskingScreen(
                        state = sos,
                        radio = radio,
                        onFixRadio = state::fixRadio,
                        words = state.sosWords,
                        onWordsChange = { state.sosWords = it },
                        onSay = state::saySos,
                        onHoldStart = startListening,
                        onHoldEnd = { stopListening(SOS_WORDS, it) },
                        listening = listening,
                        onAskLoudly = state::askLoudlyAgain,
                        onCancel = {
                            state.cancelSos()
                            resetToMain()
                        },
                        modifier = modifier
                    )
                } else {
                    SosChatScreen(
                        title = if (sos.help == HelpState.HERE) "Your helper is here" else if (sos.someoneIsComing) "Someone is coming" else "Asking others too",
                        trust = sos.trust,
                        shortAuthString = sos.shortAuthString,
                        lines = sos.chat,
                        draft = state.sosDraft,
                        onDraftChange = { state.sosDraft = it },
                        onSend = { state.sendSosChat(sos.sosIdHex) },
                        onMarkVerified = { sos.shortAuthString?.let { state.markSosVerified(sos.sosIdHex, it) } },
                        onBack = ::pop,
                        onHoldStart = startListening,
                        onHoldEnd = { stopListening(SOS_CHAT, it) },
                        listening = listening,
                        onPlay = { state.speakAgain(it.text, it.language) },
                        realApp = sos.helperRealApp,
                        actions = {
                            AskerActions(
                                helperHere = sos.help == HelpState.HERE,
                                comingSinceMs = sos.helperSinceMs,
                                onHelperHere = state::markHelperHere,
                                onAskOthers = state::askLoudlyAgain,
                                onEnd = {
                                    state.cancelSos()
                                    resetToMain()
                                }
                            )
                        },
                        modifier = modifier
                    )
                }
            }

            Route.SosHistory -> SosHistoryScreen(
                past = remember { pastSosChats() },
                onOpen = { push(Route.SosPast(it.sosIdHex)) },
                onBack = ::pop,
                modifier = modifier
            )

            is Route.SosPast -> {
                val past = remember(route.sosIdHex) { pastSosChats().firstOrNull { it.sosIdHex == route.sosIdHex } }
                if (past == null) {
                    LaunchedEffect(route.sosIdHex) { pop() }
                } else {
                    SosChatScreen(
                        title = if (past.mine) "Your SOS" else "You helped someone",
                        trust = null,
                        shortAuthString = null,
                        lines = past.lines,
                        draft = "",
                        onDraftChange = {},
                        onSend = {},
                        onMarkVerified = {},
                        onBack = ::pop,
                        onHoldStart = {},
                        onHoldEnd = {},
                        listening = false,
                        onPlay = { state.speakAgain(it.text, it.language) },
                        canWrite = false,
                        modifier = modifier
                    )
                }
            }

            Route.IncomingSos -> IncomingSosScreen(
                offers = incomingSos,
                muted = AlertCenter.sosMuted,
                onMute = AlertCenter::muteSos,
                onUnmute = AlertCenter::unmuteSos,
                onHistory = { push(Route.SosHistory) },
                onAccept = { offer ->
                    state.acceptSos(offer.sosIdHex).also { problem ->
                        if (problem == null) {
                            state.sosDraft = ""
                            push(Route.HelpingSos(offer.sosIdHex))
                        }
                    }
                },
                onDecline = { offer -> state.declineSos(offer.sosIdHex) },
                onOpen = { offer -> push(Route.HelpingSos(offer.sosIdHex)) },
                onBlock = { offer -> NetworkingRuntime.blockSos(offer.sosIdHex).also { state.refreshContacts() } },
                onBack = ::pop,
                modifier = modifier
            )

            is Route.HelpingSos -> {
                val offer = incomingSos.firstOrNull { it.sosIdHex == route.sosIdHex }
                if (offer == null) {
                    LaunchedEffect(route.sosIdHex) { pop() }
                } else {
                    SosChatScreen(
                        title = offer.words.category?.label ?: "Someone needs help",
                        trust = offer.trust,
                        shortAuthString = offer.shortAuthString,
                        lines = offer.chat,
                        draft = state.sosDraft,
                        onDraftChange = { state.sosDraft = it },
                        onSend = { state.sendSosChat(offer.sosIdHex) },
                        onMarkVerified = { offer.shortAuthString?.let { state.markSosVerified(offer.sosIdHex, it) } },
                        onBack = ::pop,
                        onHoldStart = startListening,
                        onHoldEnd = { stopListening(SOS_CHAT, it) },
                        listening = listening,
                        onPlay = { state.speakAgain(it.text, it.language) },
                        canWrite = offer.phase == IncomingSosPhase.ACTIVE,
                        realApp = offer.realApp,
                        actions = {
                            HelperActions(
                                offer = offer,
                                onStillGoing = { state.stillGoing(offer.sosIdHex) },
                                onCannotGo = {
                                    state.cannotGo(offer.sosIdHex)
                                    pop()
                                }
                            )
                        },
                        modifier = modifier
                    )
                }
            }

            Route.QrScan -> {
                val scan by people.scanState.collectAsState()
                LaunchedEffect(Unit) { people.stopScan() }
                QrScanScreen(
                    onBack = ::pop,
                    scan = scan,
                    onCode = people::onScanned,
                    onAgain = people::stopScan,
                    modifier = modifier
                )
            }

            Route.AddPerson -> {
                val code by people.code.collectAsState()
                val nearby by people.nearby.collectAsState()
                AddPersonScreen(
                    code = code,
                    radio = radio,
                    onFixRadio = state::fixRadio,
                    requests = requests,
                    onAccept = { people.accept(it.id) },
                    onDecline = { people.decline(it.id) },
                    onBlock = {
                        people.blockRequest(it.id)
                        NetworkingRuntime.sos.onBlocksChanged()
                    },
                    nearby = nearby,
                    onAsk = { people.ask(it.shortIdHex) },
                    onScan = { push(Route.QrScan) },
                    onVisible = { visible ->
                        if (visible) {
                            people.startShowing()
                            people.startLooking()
                        } else {
                            people.stopShowing()
                            people.stopLooking()
                        }
                    },
                    onBack = ::pop,
                    modifier = modifier
                )
            }

            Route.Blocked -> {
                var blocked by remember { mutableStateOf(NetworkingRuntime.database.blocked()) }
                BlockedScreen(
                    blocked = blocked,
                    onUnblock = {
                        NetworkingRuntime.unblock(it.id)
                        blocked = NetworkingRuntime.database.blocked()
                        state.refreshContacts()
                    },
                    onSos = { person, on ->
                        NetworkingRuntime.setBlocksSos(person.id, on)
                        blocked = NetworkingRuntime.database.blocked()
                    },
                    onBack = ::pop,
                    modifier = modifier
                )
            }

            Route.Live -> {
                val ended by LiveSession.ended.collectAsState()
                val hold by LiveSession.holdToTalk.collectAsState()
                val speaking by LiveSession.speaking.collectAsState()
                val problem by LiveSession.problem.collectAsState()
                val late by LiveSession.late.collectAsState()
                // What was not spoken counts as read once it has been here on the screen.
                LaunchedEffect(late) { late.keys.forEach(store::markRead) }
                val person = (live as? LiveState.With)?.person ?: ended?.person
                val contact = state.contacts.firstOrNull { it.nodeId.toHex() == person }
                if (person == null) {
                    LaunchedEffect(Unit) { pop() }
                } else {
                    LiveScreen(
                        state = live,
                        name = contact?.localName ?: "Someone",
                        verified = contact?.trustMethod == TrustMethod.QR_VERIFIED,
                        ended = ended?.why,
                        said = if (LiveSession.sinceWallMs == 0L || live is LiveState.Calling || live is LiveState.Invited) emptyList()
                        else store.messages.filter { it.peerNodeIdHex == person && it.timestamp >= LiveSession.sinceWallMs },
                        late = late,
                        holdToTalk = hold,
                        onHoldToTalk = LiveSession::setHoldToTalk,
                        speaking = speaking,
                        problem = problem ?: state.captureError?.message,
                        onPress = LiveSession::press,
                        onJoin = state::joinLive,
                        onLeave = LiveSession::leave,
                        onCallAgain = if (contact == null) null else ({ state.callLive(person) }),
                        onBack = ::pop,
                        modifier = modifier
                    )
                }
            }

            Route.Logs -> LogsScreen(
                messages = store.messages,
                onBack = ::pop,
                onOpen = { message -> push(Route.MessageDetail(message.id)) },
                modifier = modifier
            )

            Route.NewMessage -> ComposerScreen(
                draft = state.draft,
                onDraftChange = { state.draft = it },
                onDictate = { state.dictate(it) },
                recipients = state.recipients,
                selectedRecipientHex = state.selectedRecipientHex,
                onSelectRecipient = { state.selectedRecipientHex = it },
                radio = radio,
                onFixRadio = state::fixRadio,
                isSending = state.isSending,
                sendError = state.sendError,
                onDismissError = { state.sendError = null },
                sentToken = state.sentCount,
                onSend = { state.sendMessage(state.draft) {} },
                onSent = { resetToMain() },
                onBack = {
                    state.discardDraft()
                    resetToMain()
                },
                modifier = modifier
            )

            is Route.MessageDetail -> {
                val message = store.messages.firstOrNull { it.id == route.id }
                if (message == null) {
                    // The row went while the screen was open: an empty detail screen would be
                    // worse than going back to the list it came from.
                    LaunchedEffect(route.id) { pop() }
                } else {
                    MessageDetailScreen(
                        message = message,
                        onBack = ::pop,
                        onOpened = { store.markRead(message.id) },
                        onReplay = { state.speakAgain(message.body, message.languageCode) },
                        isTranscribing = state.isTranscribing,
                        onStartRecording = state::startRecording,
                        onStopRecording = state::stopRecording,
                        // A reply goes back to whoever wrote it, so the recipient is chosen for
                        // the user rather than asked for again.
                        onPttReply = {
                            message.peerNodeIdHex?.let { state.selectedRecipientHex = it }
                            state.startTranscription("REPLY")
                        },
                        onHandsFreeReply = {
                            if (state.requestCapture()) {
                                state.beginTypedMessage()
                                message.peerNodeIdHex?.let { state.selectedRecipientHex = it }
                                state.dictate()
                                push(Route.NewMessage)
                            }
                        },
                        onCall = { message.peerNodeIdHex?.let(::callLive) },
                        onTypeReply = {
                            state.beginTypedMessage()
                            message.peerNodeIdHex?.let { state.selectedRecipientHex = it }
                            push(Route.NewMessage)
                        },
                        modifier = modifier
                    )
                }
            }
        }
        }
        val invited = (live as? LiveState.Invited)?.takeIf { stack.last() != Route.Live }
        invited?.let { inviting ->
            LiveInvitationCard(
                name = personName(inviting.person),
                onJoin = {
                    state.joinLive()
                    push(Route.Live)
                },
                onNotNow = LiveSession::leave,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        // Somebody waits for an answer to a call. The other card can wait.
        added?.takeIf { invited == null }?.let { person ->
            AddedCard(
                added = person,
                onUndo = people::undoAdded,
                onRename = { name ->
                    state.contacts.firstOrNull { it.nodeId.toHex() == person.nodeIdHex }?.let { state.renameContact(it, name) }
                },
                onRemoveOlder = { older ->
                    state.contacts.firstOrNull { it.nodeId.toHex() == older.nodeIdHex }?.let(state::removeContact)
                    people.addedSeen()
                },
                onClose = people::addedSeen,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }
}

private const val SOS_WORDS = "SOS_WORDS"
private const val SOS_CHAT = "SOS_CHAT"

/** Newest first. Only the ones that are over and in which something was said. */
private fun pastSosChats() = NetworkingRuntime.database.load().filter { it.endedWallMs != null && it.lines.isNotEmpty() }.reversed()
