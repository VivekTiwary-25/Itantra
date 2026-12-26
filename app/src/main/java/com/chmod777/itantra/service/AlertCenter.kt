package com.chmod777.itantra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import com.chmod777.itantra.rules.Tone
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.SosEvent
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.ui.app.CaptureSession
import com.chmod777.itantra.ui.app.verifiedWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
    private var sosCardWanted = false
    private var again = 0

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
        settings = AlertSettings(app)
        read = ReadMarks(app)
        CaptureSession.attach(app)
        createChannels()
        val sos = NetworkingRuntime.sos
        main.launch { sos.events.collect(::onSosEvent) }
        main.launch { NetworkingRuntime.people.requests.map { it.size }.distinctUntilChanged().collect(::showRequests) }
        main.launch { sos.incomingOffers.collect(::showSosCard) }
        main.launch { NetworkingRuntime.dtn.events.filterIsInstance<DtnEvent.MessageDelivered>().collect { onMessage(it.message, it.from.localName) } }
    }

    // ------------------------------------------------------------------ SOS

    private fun onSosEvent(event: SosEvent) {
        val now = SystemClock.elapsedRealtime()
        when (event) {
            is SosEvent.Asked -> newSos(event.alertKey, event.personKey ?: event.sosIdHex, event.proven, now)
            is SosEvent.NeedsHelpAgain -> newSos("${event.sosIdHex}/${again++}", personOf(event.sosIdHex), event.proven, now)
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

    private fun personOf(sosIdHex: String) =
        NetworkingRuntime.sos.incomingOffers.value.firstOrNull { it.sosIdHex == sosIdHex }?.personKey ?: sosIdHex

    private fun newSos(alertKey: String, person: String, proven: Boolean, now: Long) {
        val sos = NetworkingRuntime.sos
        if (sos.receiving == SosReceiving.OFF) return
        desk.onSos(alertKey, person, sos.receiving, sos.helpingSomeone, listOnScreen = onScreen == OnScreen.SosList, now, proven)
        sosCardWanted = onScreen != OnScreen.SosList
        showSosCard(sos.incomingOffers.value)
    }

    /** One card for everybody who still needs someone, however many they are. */
    private fun showSosCard(all: List<IncomingSos>) {
        val needing = all.filter { it.phase == IncomingSos.Phase.OFFERED && it.needsSomeone }
        if (needing.isEmpty()) {
            desk.onNoSosLeft()
            notifications().cancel(SOS_ID)
            sosCardWanted = false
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
                .build(),
        )
    }

    fun onSosSeen() {
        sosCardWanted = false
        desk.onSosListSeen()
        notifications().cancel(SOS_ID)
        step()
    }

    fun muteSos() {
        desk.muteSos(SystemClock.elapsedRealtime())
        onSosSeen()
    }

    fun unmuteSos() = desk.sosRules.unmute()
    val sosMuted: Boolean get() = desk.sosRules.isMuted(SystemClock.elapsedRealtime())

    private fun chatCard(sosIdHex: String, title: String, text: String, mine: Boolean) {
        if (onScreen == OnScreen.SosChat(sosIdHex)) return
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

    private fun onMessage(message: DeliveredMessage, name: String) {
        val person = message.senderNodeId.toHex()
        val id = message.innerMessageId.toHex()
        texts[id] = message.text to message.language
        val clock = Calendar.getInstance()
        val alert = desk.onMessage(
            person, id, settings.forContact(person), soundsSerious = false, settings.quietHours.value,
            clock.get(Calendar.HOUR_OF_DAY) * 60 + clock.get(Calendar.MINUTE), SystemClock.elapsedRealtime(),
        )
        NetworkingRuntime.metrics.record("message_alert", mapOf("alert" to alert.name))
        if (onScreen == OnScreen.Person(person)) desk.onPersonSeen(person, keepSpeaking = alert == MessageAlert.READ_ALOUD) else showPersonCard(person, name)
        step()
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

    fun onPersonSeen(person: String) {
        desk.onPersonSeen(person)
        notifications().cancel(PERSON + person, PERSON_ID)
        step()
    }

    // ------------------------------------------------------------------ the loudspeaker

    /** The microphone just opened or closed. */
    fun onDictationChanged() { if (started) main.launch { step() } }

    private fun step() {
        val now = SystemClock.elapsedRealtime()
        val step = desk.step(SoundArbiter.Phone(player.inCall, CaptureSession.dictatingSinceMs), now)
        if (step.stop) stopSound()
        step.buzz?.let(player::buzz)
        step.start?.let(::startSound)
        if (desk.hasWork && ticking?.isActive != true) ticking = main.launch {
            while (desk.hasWork) {
                delay(TICK_MS)
                step()
            }
        }
    }

    private fun startSound(sound: Sound) {
        NetworkingRuntime.metrics.record("sound_start", mapOf("tone" to sound.tone.name, "kind" to sound.kind.name))
        if (sound.tone != Tone.SPEECH) {
            player.start(sound.tone) { ended(sound.id) }
            return
        }
        val (text, language) = texts[sound.id] ?: return ended(sound.id)
        speaking = main.launch {
            val job = launch(Dispatchers.Default) {
                ItantraNetwork.recordProductTiming("product_tts_start", mapOf("lang" to language))
                runCatching { CaptureSession.speech.speak(text, language) }.onFailure { Log.e(LATENCY_TAG, "[TTS] failed lang=$language", it) }
                ItantraNetwork.recordProductTiming("product_tts_returned", mapOf("lang" to language))
            }
            job.join()
            texts.remove(sound.id)
            ended(sound.id)
        }
    }

    private fun stopSound() {
        NetworkingRuntime.metrics.record("sound_stop", emptyMap())
        player.stop()
        speaking?.cancel()
        speaking = null
        CaptureSession.speech.stopSpeaking()
    }

    private fun ended(id: String) {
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
    private const val ACTION_SOS_SEEN = "com.chmod777.itantra.action.SOS_SEEN"
    private const val ACTION_MUTE_SOS = "com.chmod777.itantra.action.MUTE_SOS"
    private const val ACTION_BLOCK_SOS = "com.chmod777.itantra.action.BLOCK_SOS"
    private const val ACTION_PLAY = "com.chmod777.itantra.action.PLAY"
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
