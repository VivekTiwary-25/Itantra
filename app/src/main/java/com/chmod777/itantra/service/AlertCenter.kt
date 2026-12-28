package com.chmod777.itantra.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.chmod777.itantra.LATENCY_TAG
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.R
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DeliveredMessage
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.AlertDesk
import com.chmod777.itantra.rules.MessageAlert
import com.chmod777.itantra.rules.Sound
import com.chmod777.itantra.rules.SoundArbiter
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.rules.TestRing
import com.chmod777.itantra.rules.Tone
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.SosEvent
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SampleSentence
import com.chmod777.itantra.rules.SeriousWords
import com.chmod777.itantra.voice.LiveSession
import com.chmod777.itantra.ui.app.CaptureSession
import com.chmod777.itantra.ui.app.verifiedWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Turns what happens into cards and sounds, with or without a screen open. [AlertDesk] decides what
 * may sound; this class only carries it out. Everything here runs on the main thread.
 */
object AlertCenter {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val desk = AlertDesk()
    private lateinit var app: Context
    private lateinit var player: SoundPlayer
    lateinit var settings: AlertSettings
        private set
    lateinit var read: ReadMarks
        private set
    private var started = false
    private var ticking: Job? = null
    private var speaking: Job? = null

    private val texts = HashMap<String, Pair<String, String>>()
    private val serious = HashMap<String, SeriousWords>()
    /** A tone is playing. Speech says for itself when it can be heard. */
    @Volatile private var toneOn = false
    @Volatile private var lastToneMs = -1_000_000L
    private var sosCardWanted = false
    /** The card of this alarm also fills the screen. */
    private var sosFullScreen = false

    /** What the user is looking at right now, set by the screens and null in the background. */
    var onScreen: OnScreen? = null
        set(value) {
            field = value
            when (value) {
                OnScreen.SosList -> onSosSeen()
                is OnScreen.Person -> onPersonSeen(value.nodeIdHex)
                is OnScreen.SosChat -> notifications().cancel(value.sosIdHex, CHAT_ID)
                OnScreen.Requests -> notifications().cancel(REQUESTS_ID)
                null -> Unit
            }
        }

    sealed interface OnScreen {
        data object SosList : OnScreen
        data object Requests : OnScreen
        data class SosChat(val sosIdHex: String) : OnScreen
        data class Person(val nodeIdHex: String) : OnScreen
    }

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        player = SoundPlayer(app)
        SosFlash.cleanUp(app)
        settings = AlertSettings(app)
        read = ReadMarks(app)
        CaptureSession.attach(app)
        Awake.init(app)
        LiveSession.init(app)
        createChannels()
        val sos = NetworkingRuntime.sos
        recallSosSounds(sos.incomingOffers.value)
        // Cards from before the app was restarted.
        runCatching { app.getSystemService(android.app.NotificationManager::class.java).activeNotifications.filter { it.id == CHAT_ID }.mapNotNullTo(helpingCards) { it.tag } }
        sos.outgoing.value?.let { helpingCards -= it.sosIdHex }
        main.launch { sos.events.collect(::onSosEvent) }
        main.launch { NetworkingRuntime.people.requests.map { it.size }.distinctUntilChanged().collect(::showRequests) }
        main.launch { sos.incomingOffers.collect { dropHelpingCards(it); showSosCard(it) } }
        main.launch { NetworkingRuntime.dtn.events.filterIsInstance<DtnEvent.MessageDelivered>().collect(::onMessage) }
        main.launch { LiveSession.state.collect(::onLive) }
        // Asking more people, and noticing that a helper is gone, are timers too.
        main.launch { combine(sos.outgoing, sos.incomingOffers) { mine, _ -> mine != null || sos.helpingSomeone }.distinctUntilChanged().collect { Awake.hold("sos", it) } }
    }

    // ------------------------------------------------------------------ SOS

    private fun onSosEvent(event: SosEvent) {
        val now = SystemClock.elapsedRealtime()
        when (event) {
            is SosEvent.Asked -> newSos(event.alertKey, event.personKey ?: event.sosIdHex, event.proven, now)
            is SosEvent.NeedsHelpAgain -> newSos("${event.sosIdHex}/again/${System.currentTimeMillis()}", personOf(event.sosIdHex), event.proven, now)
            is SosEvent.HelperAccepted -> chatCard(event.sosIdHex, "Someone is coming", "They accepted your SOS.", mine = true)
            is SosEvent.HelperGone -> chatCard(event.sosIdHex, "Your helper is not coming", "Asking other people again.", mine = true)
            is SosEvent.ChatLine -> if (!event.line.fromMe) {
                val mine = NetworkingRuntime.sos.outgoing.value?.sosIdHex == event.sosIdHex
                chatCard(event.sosIdHex, if (mine) "Your helper" else "The person you are helping", event.line.text, mine)
            }
            is SosEvent.Ended -> notifications().cancel(event.sosIdHex, CHAT_ID)
        }
        step()
    }

    private val soundMemory by lazy { app.getSharedPreferences(SOUND_MEMORY, Context.MODE_PRIVATE) }

    /** Before anything can ring: which SOS made their sound already. An alarm that nobody has seen goes on, and so does its card. */
    private fun recallSosSounds(offers: List<IncomingSos>) {
        desk.sosRules.recall(soundMemory.getString(SOUND_MEMORY, null) ?: return, SystemClock.elapsedRealtime(), System.currentTimeMillis())
        if (desk.sosRules.nextTickAt() == null) return
        sosCardWanted = true
        showSosCard(offers)
        step()
    }

    private fun keepSosSounds(now: Long) {
        if (desk.sosRules.takeChanged()) soundMemory.edit().putString(SOUND_MEMORY, desk.sosRules.memory(now, System.currentTimeMillis())).apply()
    }

    private fun personOf(sosIdHex: String) =
        NetworkingRuntime.sos.incomingOffers.value.firstOrNull { it.sosIdHex == sosIdHex }?.personKey ?: sosIdHex

    private fun newSos(alertKey: String, person: String, proven: Boolean, now: Long) {
        val sos = NetworkingRuntime.sos
        if (sos.receiving == SosReceiving.OFF) return
        desk.onSos(alertKey, person, sos.receiving, sos.helpingSomeone, listOnScreen = onScreen == OnScreen.SosList, now, proven)
        sosCardWanted = onScreen != OnScreen.SosList
        showSosCard(sos.incomingOffers.value)
    }

    val sosAlarmRunning: Boolean get() = desk.sosRules.alarmRunning

    /** Somebody is looking at it, so the sound and the card are enough. */
    private fun phoneInUse() = app.getSystemService(PowerManager::class.java).isInteractive && !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** The first ring of an alarm on a phone that is locked or dark: over the whole screen, and with light. */
    private fun lightUp(sound: Sound) {
        if (!sound.light || phoneInUse()) return
        if (settings.flashForSos) SosFlash.start(app, sound.lastsMs ?: return)
        // Android opens the page only for a card that is new.
        notifications().cancel(SOS_ID)
        sosFullScreen = true
        showSosCard(NetworkingRuntime.sos.incomingOffers.value)
    }

    /** One card for everybody who still needs someone, however many they are. */
    private fun showSosCard(all: List<IncomingSos>) {
        val needing = all.filter { it.phase == IncomingSos.Phase.OFFERED && it.needsSomeone }
        if (needing.isEmpty()) {
            desk.onNoSosLeft()
            notifications().cancel(SOS_ID)
            sosCardWanted = false
            sosFullScreen = false
            step()
            return
        }
        if (!sosCardWanted) return
        val title = if (needing.size == 1) "Someone nearby needs help" else "${needing.size} people nearby need help"
        val style = NotificationCompat.InboxStyle()
        needing.take(6).forEach { style.addLine(wordsOf(it)) }
        notifications().notify(
            SOS_ID,
            card(SOS_CHANNEL, open(OPEN_SOS_LIST))
                .setContentTitle(title)
                .setContentText(wordsOf(needing.first()))
                .setStyle(style)
                .setNumber(needing.size)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setDeleteIntent(action(ACTION_SOS_SEEN))
                .addAction(0, "See all", open(OPEN_SOS_LIST))
                .addAction(0, "Mute all SOS for 1 hour", action(ACTION_MUTE_SOS))
                // With several people on one card it would not be clear who is meant.
                .apply { needing.singleOrNull()?.let { addAction(0, "Block", action(ACTION_BLOCK_SOS, it.sosIdHex)) } }
                .apply { if (sosFullScreen) setFullScreenIntent(PendingIntent.getActivity(app, 0, Intent(app, SosAlertActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE), true) }
                .build(),
        )
    }

    fun onSosSeen() {
        sosCardWanted = false
        sosFullScreen = false
        desk.onSosListSeen()
        notifications().cancel(SOS_ID)
        step()
    }

    fun muteSos() {
        desk.muteSos(SystemClock.elapsedRealtime())
        onSosSeen()
    }

    fun unmuteSos() {
        desk.sosRules.unmute()
        keepSosSounds(SystemClock.elapsedRealtime())
    }
    val sosMuted: Boolean get() = desk.sosRules.isMuted(SystemClock.elapsedRealtime())

    /** People being helped whose words stand on a card. */
    private val helpingCards = HashSet<String>()

    /** Blocked or gone from the list: their words do not stay on a card. */
    private fun dropHelpingCards(all: List<IncomingSos>) {
        val gone = helpingCards.filter { id -> all.none { it.sosIdHex == id } }
        gone.forEach { notifications().cancel(it, CHAT_ID) }
        helpingCards -= gone.toSet()
    }

    private fun chatCard(sosIdHex: String, title: String, text: String, mine: Boolean) {
        if (onScreen == OnScreen.SosChat(sosIdHex)) return
        if (!mine) helpingCards += sosIdHex
        notifications().notify(
            sosIdHex, CHAT_ID,
            card(SOS_CHANNEL, open(if (mine) OPEN_OWN_SOS else OPEN_HELPING + sosIdHex)).setContentTitle(title).setContentText(text).setAutoCancel(true).build(),
        )
        desk.onOwnSos(SystemClock.elapsedRealtime())
    }

    /** Strangers share one silent line, however many they are. It says nothing about who they are. */
    private fun showRequests(count: Int) {
        if (count == 0) return notifications().cancel(REQUESTS_ID)
        if (onScreen == OnScreen.Requests) return
        notifications().notify(
            REQUESTS_ID,
            card(REQUEST_CHANNEL, open(OPEN_REQUESTS))
                .setContentTitle(if (count == 1) "1 new person wants to message you" else "$count new people want to message you")
                .setAutoCancel(true)
                .build(),
        )
    }

    // ------------------------------------------------------------------ messages

    /** What each person last wrote in, since the app started. */
    private val languages = HashMap<String, String>()

    /** Loading a voice takes seconds, so it starts while the chime or the ringing is still heard. */
    /** Slow speech work never runs on the threads that Bluetooth uses: a phone has only as many of those as it has cores. */
    private fun prepareVoice(language: String) { main.launch(Dispatchers.IO) { CaptureSession.speech.prepareVoice(language) } }

    private fun onMessage(event: DtnEvent.MessageDelivered) {
        val message = event.message
        val name = event.from.localName
        val person = message.senderNodeId.toHex()
        val id = message.innerMessageId.toHex()
        texts[id] = message.text to message.language
        languages[person] = message.language
        if (event.liveIdHex != null && LiveSession.onSaid(person, event.liveIdHex, event.directPeer)) {
            if (!LiveSession.speaksAloud(id, event.ageMs)) {
                // Shown in the session with its time. It stays unread until it has been on the screen.
                NetworkingRuntime.metrics.record("live_too_late", mapOf("age_ms" to event.ageMs))
                texts.remove(id)
                if (!NetworkingRuntime.appOpen) showPersonCard(person, name)
                return
            }
            // Both said yes to hearing each other. No card, no limit, no quiet hours.
            prepareVoice(message.language)
            desk.say(person, id, SystemClock.elapsedRealtime())
            read.mark(listOf(id))
            step()
            return
        }
        val wanted = settings.forContact(person)
        val alert = alertFor(person, id, wanted, soundsSerious = wanted.ringIfSerious && soundsSerious(message))
        NetworkingRuntime.metrics.record("message_alert", mapOf("alert" to alert.name))
        if (alert == MessageAlert.READ_ALOUD) prepareVoice(message.language)
        if (onScreen == OnScreen.Person(person)) desk.onPersonSeen(person, keepSpeaking = alert == MessageAlert.READ_ALOUD) else showPersonCard(person, name)
        if (alert == MessageAlert.PRIORITY_RING && desk.isRingingFor(person)) showPriorityCard(person, name)
        step()
    }

    private fun alertFor(person: String, id: String, wanted: ContactAlertSettings, soundsSerious: Boolean): MessageAlert {
        val clock = Calendar.getInstance()
        return desk.onMessage(
            person, id, wanted, soundsSerious, settings.quietHours.value,
            clock.get(Calendar.HOUR_OF_DAY) * 60 + clock.get(Calendar.MINUTE), SystemClock.elapsedRealtime(),
        )
    }

    /** Looked at on this phone only, and only for people the user switched it on for. */
    private fun soundsSerious(message: DeliveredMessage): Boolean {
        // English and Indian words in Latin letters turn up in messages of every language.
        val words = serious.getOrPut(message.language) {
            SeriousWords.of(*listOf(message.language, "en").distinct().mapNotNull { language ->
                runCatching { app.assets.open("serious/$language.txt").bufferedReader().use { it.readText() } }.getOrNull()
            }.toTypedArray())
        }
        return words.isSerious(message.text)
    }

    // ------------------------------------------------------------------ priority people

    /** Covers the whole screen, also a locked one, while it rings. */
    private fun showPriorityCard(person: String, name: String) {
        val ring = Intent(app, PriorityActivity::class.java).setData(Uri.parse("itantra:$person")).putExtra(PriorityActivity.NAME, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val full = PendingIntent.getActivity(app, 0, ring, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        notifications().notify(
            PRIORITY_TAG + person, PRIORITY_ID,
            card(PRIORITY_CHANNEL, full)
                .setContentTitle(if (person == TEST_PERSON) "Test ring" else "$name wrote to you")
                .setContentText("Rings like an alarm until you look.")
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(full, true)
                .setDeleteIntent(action(ACTION_PRIORITY_SEEN, person))
                .addAction(0, "I have seen it", action(ACTION_PRIORITY_SEEN, person))
                .build(),
        )
    }

    /** Null once nobody has to look any more. */
    fun isRingingFor(person: String) = desk.isRingingFor(person)

    /** The same ring, the same card and the same volume as the real one. */
    private val test = TestRing(
        PlanConfig.DEFAULT,
        ring = {
            desk.testRing(TEST_PERSON, SystemClock.elapsedRealtime())
            showPriorityCard(TEST_PERSON, "")
            step()
        },
        isRinging = { desk.isRingingFor(TEST_PERSON) },
        stop = { onPersonSeen(TEST_PERSON) },
    )
    val testRingStep get() = test.step

    /** Goes on with the screen off: the phone is kept awake until it is over. */
    fun testRing() {
        main.launch {
            Awake.hold("test", true)
            try { test.run() } finally { Awake.hold("test", false) }
        }
    }

    /** Whether anything on this phone is meant to ring like an alarm. */
    fun wantsAlarms() = NetworkingRuntime.receiving.value == SosReceiving.FIRST_RESPONDER ||
        NetworkingRuntime.database.all().any { person -> settings.forContact(person.nodeId.toHex()).let { it.ringIfSerious || it.priorityHours != null } }

    // ------------------------------------------------------------------ live session

    private var invited: String? = null

    private fun onLive(state: LiveState) {
        if (state is LiveState.With && state !is LiveState.Open) prepareVoice(languages[state.person] ?: LiveSession.language)
        val inviting = state as? LiveState.Invited
        if (inviting?.person == invited) return
        invited = inviting?.person
        if (inviting != null) {
            // What reads aloud has nothing to read here. Everything else sounds as the user chose for this person.
            val wanted = settings.forContact(inviting.person).let { if (it.sound == ContactSound.READ_ALOUD) it.copy(sound = ContactSound.CHIME) else it }
            alertFor(inviting.person, "live:" + inviting.id, wanted, soundsSerious = false)
            step()
        } else (state as? LiveState.Open)?.let { onPersonSeen(it.person) }
        showInvitation()
    }

    /** Inside the app the invitation is on the screen already. */
    fun showInvitation() {
        val person = invited
        if (person == null || NetworkingRuntime.appOpen) return notifications().cancel(INVITE_ID)
        notifications().notify(
            INVITE_ID,
            card(LIVE_CHANNEL, open(OPEN_LIVE))
                .setContentTitle("${nameOf(person)} wants to talk live")
                .setContentText("Your microphone stays off until you join.")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setDeleteIntent(action(ACTION_NOT_NOW))
                .addAction(0, "Not now", action(ACTION_NOT_NOW))
                .addAction(0, "Join", open(OPEN_LIVE_JOIN))
                .build(),
        )
    }

    internal fun onLiveMissed(person: String) {
        notifications().notify(
            MISSED + person, INVITE_ID,
            card(MESSAGE_CHANNEL, open(OPEN_LOGS)).setContentTitle("${nameOf(person)} wanted to talk live").setAutoCancel(true).build(),
        )
    }

    private fun nameOf(person: String) = NetworkingRuntime.database.all().firstOrNull { it.nodeId.toHex() == person }?.localName ?: "Someone"

    /** Blocked or removed: nothing of theirs rings or stays open. */
    fun onPersonGone(person: String) {
        if (!started) return
        main.launch(Dispatchers.Main) {
            LiveSession.onPersonGone(person)
            onPersonSeen(person)
        }
    }

    private fun unreadFrom(person: String): List<DeliveredMessage> = NetworkingRuntime.dtn.deliveredMessages()
        .filter { it.senderNodeId.toHex() == person && it.innerMessageId.toHex() !in read.ids.value }
        .sortedBy { it.receivedWallMs }

    /** One card per person. Beyond [MAX_PERSON_CARDS] people they share one, so an SOS always has room. */
    private fun showPersonCard(person: String, name: String) {
        val unread = unreadFrom(person).ifEmpty { return }
        val shown = notifications().activeNotifications.mapNotNull { it.tag }.filter { it.startsWith(PERSON) }
        if (PERSON + person !in shown && shown.size >= MAX_PERSON_CARDS) {
            notifications().notify(
                MORE_ID,
                card(MESSAGE_CHANNEL, open(OPEN_LOGS)).setContentTitle("More new messages").setContentText("Tap to see them all.").setAutoCancel(true).build(),
            )
            return
        }
        val style = NotificationCompat.InboxStyle()
        unread.takeLast(6).forEach { style.addLine(it.text) }
        notifications().notify(
            PERSON + person, PERSON_ID,
            card(MESSAGE_CHANNEL, action(ACTION_PLAY, person))
                .setContentTitle(if (unread.size == 1) name else "$name (${unread.size})")
                .setContentText(unread.last().text)
                .setSubText(verifiedWord(NetworkingRuntime.database.byNodeId(unread.last().senderNodeId)?.trustMethod == TrustMethod.QR_VERIFIED) + " · Tap to play")
                .setStyle(style)
                .setNumber(unread.size)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .addAction(0, "Play", action(ACTION_PLAY, person))
                .addAction(0, "Open", open(OPEN_PERSON + person))
                .build(),
        )
    }

    /** Plays everything unread from this person, each message in the voice of its language. */
    private fun play(person: String) {
        val now = SystemClock.elapsedRealtime()
        val unread = unreadFrom(person)
        desk.onPersonSeen(person, keepSpeaking = true)
        notifications().cancel(PRIORITY_TAG + person, PRIORITY_ID)
        unread.forEachIndexed { i, message ->
            val id = message.innerMessageId.toHex()
            texts[id] = message.text to message.language
            desk.say(person, id, now + i)
        }
        read.mark(unread.map { it.innerMessageId.toHex() })
        notifications().cancel(PERSON + person, PERSON_ID)
        step()
    }

    /** A tap on "play" inside the app. */
    fun playOnce(text: String, languageCode: String) {
        val now = SystemClock.elapsedRealtime()
        val id = "replay:$now"
        texts[id] = text to languageCode
        desk.say("me", id, now)
        step()
    }

    /** Lets the user hear a sound in the settings. Read aloud says a harmless sentence, never a message. */
    fun preview(sound: ContactSound, languageCode: String) {
        val id = desk.preview(sound, SystemClock.elapsedRealtime())
        if (sound == ContactSound.READ_ALOUD) {
            val language = languageCode.takeIf { it in SampleSentence.ALL } ?: "en"
            texts[id] = SampleSentence.ALL.getValue(language) to language
        }
        step()
    }

    fun stopPreview() {
        desk.stopPreview()
        step()
    }

    fun onPersonSeen(person: String) {
        desk.onPersonSeen(person)
        notifications().cancel(PERSON + person, PERSON_ID)
        notifications().cancel(PRIORITY_TAG + person, PRIORITY_ID)
        step()
    }

    // ------------------------------------------------------------------ the loudspeaker

    /** True while this phone makes a sound, and for the moment after it that a room needs to go quiet. */
    internal fun hearsItself(): Boolean {
        val voice = CaptureSession.speech
        // Preparing a sentence can take seconds. What the user says meanwhile must not be lost.
        return toneOn || voice.audible || SystemClock.elapsedRealtime() - maxOf(lastToneMs, voice.lastAudibleMs) < PlanConfig.DEFAULT.ownVoiceTailMs
    }

    val inCall: Boolean get() = player.inCall

    /** The microphone just opened or closed. */
    fun onDictationChanged() { if (started) main.launch { step() } }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        val step = desk.step(SoundArbiter.Phone(player.inCall, CaptureSession.dictatingSinceMs), now)
        keepSosSounds(now)
        if (step.stop) stopSound()
        step.buzz?.let(player::buzz)
        step.start?.let(::startSound)
        Awake.hold("sounds", desk.hasWork)
        if (desk.hasWork && ticking?.isActive != true) ticking = main.launch {
            while (desk.hasWork) {
                delay(TICK_MS)
                step()
            }
        }
    }

    private fun startSound(sound: Sound) {
        toneOn = sound.tone != Tone.SPEECH
        val stopsBefore = stops
        // Whatever is wrong with the light or the screen, the alarm rings.
        runCatching { lightUp(sound) }.onFailure { NetworkingRuntime.metrics.record("sos_light", mapOf("state" to "failed", "cause" to it.javaClass.simpleName)) }
        // The last SOS ended in this very moment. Starting now would be a sound that nothing stops.
        if (stops != stopsBefore) return
        NetworkingRuntime.metrics.record("sound_start", mapOf("tone" to sound.tone.name, "kind" to sound.kind.name))
        if (sound.tone != Tone.SPEECH) {
            player.start(sound.tone) { ended(sound.id) }
            return
        }
        val (text, language) = texts[sound.id] ?: return ended(sound.id)
        speaking = main.launch {
            val job = launch(Dispatchers.IO) {
                ItantraNetwork.recordProductTiming("product_tts_start", mapOf("lang" to language))
                runCatching { CaptureSession.speech.speak(text, language) }.onFailure { Log.e(LATENCY_TAG, "[TTS] failed lang=$language", it) }
                ItantraNetwork.recordProductTiming("product_tts_returned", mapOf("lang" to language))
            }
            job.join()
            texts.remove(sound.id)
            ended(sound.id)
        }
    }

    private var stops = 0

    private fun stopSound() {
        stops++
        SosFlash.stop()
        NetworkingRuntime.metrics.record("sound_stop", emptyMap())
        quiet()
        player.stop()
        speaking?.cancel()
        speaking = null
        CaptureSession.speech.stopSpeaking()
    }

    private fun quiet() {
        if (toneOn) lastToneMs = SystemClock.elapsedRealtime()
        toneOn = false
    }

    private fun ended(id: String) {
        SosFlash.stop()
        quiet()
        desk.finished(id)
        main.launch { step() }
    }

    // ------------------------------------------------------------------ cards

    private fun createChannels() {
        // All silent: the app plays its own sounds, so that every rule about them is in one place.
        fun channel(id: String, name: String, importance: Int, about: String) = NotificationChannel(id, name, importance).apply {
            description = about
            setSound(null, null)
            enableVibration(false)
        }
        notifications().createNotificationChannels(
            listOf(
                channel(SOS_CHANNEL, "SOS", NotificationManager.IMPORTANCE_HIGH, "People nearby who need help"),
                channel(MESSAGE_CHANNEL, "Messages", NotificationManager.IMPORTANCE_DEFAULT, "One card for each person who writes to you"),
                channel(PRIORITY_CHANNEL, "Priority people", NotificationManager.IMPORTANCE_HIGH, "Messages from people you let ring like an alarm"),
                channel(LIVE_CHANNEL, "Live sessions", NotificationManager.IMPORTANCE_HIGH, "Someone wants to talk with you live"),
                channel(REQUEST_CHANNEL, "New people", NotificationManager.IMPORTANCE_LOW, "People who are not your contacts yet and want to message you"),
            ),
        )
    }

    private fun card(channel: String, tap: PendingIntent): NotificationCompat.Builder = NotificationCompat.Builder(app, channel)
        .setSmallIcon(R.drawable.ic_stat_itantra)
        .setContentIntent(tap)
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)

    /** Opens the app at a place. The data makes Android keep the intents apart. */
    private fun open(where: String) = PendingIntent.getActivity(
        app, 0,
        Intent(app, MainActivity::class.java).setData(Uri.parse("itantra:$where")).putExtra(EXTRA_OPEN, where).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun action(name: String, person: String = "") = PendingIntent.getBroadcast(
        app, 0, Intent(app, AlertActionReceiver::class.java).setAction(name).setData(Uri.parse("itantra:$person")), PendingIntent.FLAG_IMMUTABLE,
    )

    internal fun onAction(name: String?, person: String) {
        when (name) {
            ACTION_SOS_SEEN -> onSosSeen()
            ACTION_MUTE_SOS -> muteSos()
            ACTION_PLAY -> play(person)
            ACTION_BLOCK_SOS -> NetworkingRuntime.blockSos(person)
            ACTION_NOT_NOW -> LiveSession.leave()
            // The ring was seen. The message itself keeps its card until it is opened.
            ACTION_PRIORITY_SEEN -> {
                desk.onPersonSeen(person)
                notifications().cancel(PRIORITY_TAG + person, PRIORITY_ID)
                step()
            }
        }
    }

    private fun notifications() = app.getSystemService(NotificationManager::class.java)

    fun wordsOf(sos: IncomingSos): String = when {
        sos.words.text.isNotBlank() -> sos.words.text
        sos.words.category != null -> sos.words.category.label
        else -> NOT_SPOKEN
    }

    const val NOT_SPOKEN = "Has not spoken. May be unable to."
    const val EXTRA_OPEN = "open"
    const val OPEN_SOS_LIST = "sos-list"
    const val OPEN_OWN_SOS = "own-sos"
    const val OPEN_HELPING = "helping:"
    const val OPEN_LOGS = "logs"
    const val OPEN_REQUESTS = "requests"
    const val OPEN_PERSON = "person:"
    const val OPEN_LIVE = "live"
    const val OPEN_LIVE_JOIN = "live-join"
    const val TEST_PERSON = "test"
    private const val SOUND_MEMORY = "sos_sounds"
    private const val ACTION_NOT_NOW = "com.chmod777.itantra.action.NOT_NOW"
    internal const val ACTION_PRIORITY_SEEN = "com.chmod777.itantra.action.PRIORITY_SEEN"
    internal const val ACTION_PLAY = "com.chmod777.itantra.action.PLAY"
    private const val PRIORITY_CHANNEL = "priority"
    private const val LIVE_CHANNEL = "live"
    private const val PRIORITY_TAG = "priority:"
    private const val MISSED = "missed:"
    private const val PRIORITY_ID = 7400
    private const val INVITE_ID = 7500
    private const val ACTION_SOS_SEEN = "com.chmod777.itantra.action.SOS_SEEN"
    private const val ACTION_MUTE_SOS = "com.chmod777.itantra.action.MUTE_SOS"
    private const val ACTION_BLOCK_SOS = "com.chmod777.itantra.action.BLOCK_SOS"
    private const val SOS_CHANNEL = "sos"
    private const val MESSAGE_CHANNEL = "messages"
    private const val REQUEST_CHANNEL = "requests"
    private const val PERSON = "person:"
    private const val SOS_ID = 7100
    private const val CHAT_ID = 7101
    private const val PERSON_ID = 7200
    private const val MORE_ID = 7201
    private const val REQUESTS_ID = 7300
    private const val MAX_PERSON_CARDS = 20
    private const val TICK_MS = 1_000L
}

/** Buttons on the cards. They work with the phone locked and the app closed. */
class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ItantraNetwork.init(context)
        AlertCenter.onAction(intent.action, intent.data?.schemeSpecificPart.orEmpty())
    }
}
