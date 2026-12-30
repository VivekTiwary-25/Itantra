package com.chmod777.itantra.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.live.LiveCall
import com.chmod777.itantra.live.LiveEnd
import com.chmod777.itantra.live.LiveSignal
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.protocol.LiveTag
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.TextLanguage
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.Awake
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.ui.app.CaptureError
import com.chmod777.itantra.ui.app.CaptureSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch

/**
 * The live session of this phone: [LiveCall] decides, this carries it out. It opens the microphone
 * only while both people are in. Main thread only.
 */
internal object LiveSession {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** One after the other, so that sentences leave in the order they were spoken. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val sending = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val config = PlanConfig.DEFAULT
    private val call = LiveCall(config) { Primitives.randomBytes(LiveTag.ID_BYTES).toHex() }
    private lateinit var app: Context
    private var ticking: Job? = null

    private val mutableState = MutableStateFlow<LiveState>(LiveState.Idle)
    val state: StateFlow<LiveState> = mutableState
    private val mutableEnded = MutableStateFlow<LiveCall.Ended?>(null)
    /** How the last one ended, until the next one starts. */
    val ended: StateFlow<LiveCall.Ended?> = mutableEnded

    /** On: a walkie-talkie. Off: the microphone stays open, like on the phone. */
    private val mutableHold = MutableStateFlow(true)
    val holdToTalk: StateFlow<Boolean> = mutableHold
    private val mutableSpeaking = MutableStateFlow(false)
    /** The user is being heard right now. */
    val speaking: StateFlow<Boolean> = mutableSpeaking
    /** Sentences that came too late to be spoken, and when they were said, on this phone's clock. */
    private val mutableLate = MutableStateFlow<Map<String, Long>>(emptyMap())
    val late: StateFlow<Map<String, Long>> = mutableLate

    private val mutableProblem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = mutableProblem

    /** Wall clock, to show what was said in this session and nothing older. */
    var sinceWallMs = 0L
        private set
    var language = "en"
    private var pressed = false
    private var talk: Talk? = null
    private var partnerSession: String? = null
    /** What the partner's phone last called itself in the air. */
    private var partnerPhone: String? = null

    fun init(context: Context) {
        app = context.applicationContext
        mutableHold.value = prefs().getBoolean(HOLD, true)
        main.launch {
            NetworkingRuntime.dtn.events.filterIsInstance<DtnEvent.LiveSignalled>().collect {
                met(it.from.nodeId.toHex(), it.directPeer, it.phoneHex)
                perform(call.onSignal(it.from.nodeId.toHex(), it.liveIdHex, it.signal, now()))
            }
        }
    }

    private fun prefs() = app.getSharedPreferences("live", Context.MODE_PRIVATE)
    private fun now() = SystemClock.elapsedRealtime()

    // ------------------------------------------------------------------ what the user does

    fun start(person: String, language: String) {
        this.language = language
        mutableEnded.value = null
        perform(call.call(person, now()))
    }

    fun join(language: String) {
        this.language = language
        perform(call.join(now()))
    }

    fun leave() = perform(call.leave())

    fun setHoldToTalk(on: Boolean) {
        mutableHold.value = on
        prefs().edit().putBoolean(HOLD, on).apply()
        pressed = false
        updateMicrophone()
    }

    /** The big button, in walkie-talkie mode. */
    fun press(down: Boolean) {
        pressed = down
        updateMicrophone()
    }

    /** Blocked or removed. */
    fun onPersonGone(person: String) {
        call.onPersonGone(person)
        perform(emptyList())
    }

    // ------------------------------------------------------------------ what arrives

    /** An ordinary message that was spoken in a session. True: it belongs to the one that is open, so it is played at once. */
    fun onSaid(person: String, liveId: String, directPeer: String?): Boolean {
        met(person, directPeer)
        perform(call.onSignal(person, liveId, LiveSignal.SAY, now()))
        return (call.state as? LiveState.Open)?.let { it.person == person && it.id == liveId } == true
    }

    /** False when it is only shown, because it was too long on its way. */
    fun speaksAloud(messageId: String, ageMs: Long): Boolean {
        if (call.speaksAloud(ageMs)) return true
        mutableLate.value += messageId to System.currentTimeMillis() - ageMs
        return false
    }

    private fun met(person: String, directPeer: String?, phoneHex: String? = null) {
        if ((call.state as? LiveState.With)?.person?.let { it != person } == true) return
        directPeer?.let { partnerSession = it }
        phoneHex?.let { partnerPhone = it }
    }

    // ------------------------------------------------------------------ carrying it out

    private fun perform(sends: List<LiveCall.Send>) {
        sends.forEach { send ->
            val lifetime = if (send.signal == LiveSignal.INVITE) config.liveInviteMs else if (send.signal == LiveSignal.HERE) config.liveSilentMs else config.liveEndMs
            sending.launch {
                runCatching { NetworkingRuntime.dtn.sendLiveSignal(bytes(send.person), LiveTag(bytes(send.id), send.signal, NetworkingRuntime.phoneInTheAir()), lifetime) }
                    .onFailure { NetworkingRuntime.metrics.record("live_send_failed", mapOf("signal" to send.signal.name, "cause" to it.message)) }
            }
        }
        val before = mutableState.value
        val state = call.state
        if (state is LiveState.Open && (before as? LiveState.Open)?.id != state.id) {
            sinceWallMs = System.currentTimeMillis()
            mutableLate.value = emptyMap()
            mutableProblem.value = null
        }
        mutableState.value = state
        if (state::class != before::class) NetworkingRuntime.metrics.record("live", mapOf("state" to state::class.simpleName))
        call.takeEnded().forEach {
            NetworkingRuntime.metrics.record("live_ended", mapOf("why" to it.why.name))
            if (it.why == LiveEnd.MISSED) AlertCenter.onLiveMissed(it.person) else mutableEnded.value = it
        }
        if (state !is LiveState.With) {
            partnerSession = null
            partnerPhone = null
            pressed = false
        }
        val together = state is LiveState.Open || state is LiveState.Calling
        NetworkingRuntime.setLivePartner(partnerSession.takeIf { together }, partnerPhone.takeIf { together }, talking = state is LiveState.Open, calling = state is LiveState.Calling)
        Awake.hold("live", state is LiveState.With)
        updateMicrophone()
        if (state !is LiveState.Idle && ticking?.isActive != true) ticking = main.launch {
            while (call.state !is LiveState.Idle) {
                delay(1_000)
                perform(call.tick(now()))
            }
        }
    }

    // ------------------------------------------------------------------ the microphone

    /** Call after anything that may open or close it, also when something else wants the microphone. */
    fun updateMicrophone() {
        val open = call.state as? LiveState.Open
        val wanted = open != null && (pressed || !mutableHold.value) && !CaptureSession.busy && !DictationSession.listening && !AlertCenter.inCall
        talk?.let { now ->
            if (wanted && now.person == open?.person && now.id == open.id && now.language == language) return
            Ears.close(now)
            onMicrophone(false)
            talk = null
        }
        if (!wanted || open == null) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mutableProblem.value = "Microphone permission is off. You can listen, but not talk."
            return
        }
        if (!CaptureSession.speech.canTranscribe(language)) {
            mutableProblem.value =
                if (CaptureSession.missingModel() == CaptureError.MODEL_NOT_READY) "Speech is still being prepared after the installation. You can listen, but not talk yet."
                else "Speech recognition for this language isn't installed on this phone. You can listen, but not talk."
            return
        }
        val next = Talk(open.person, open.id, language)
        if (!Ears.open(app, language, next)) {
            mutableProblem.value = "Another app is using the microphone."
            return
        }
        mutableProblem.value = null
        talk = next
        // Holding the button means "listen to me now": what is playing waits.
        if (mutableHold.value) onMicrophone(true)
    }

    /** Sends one sentence to the partner, at once. */
    fun say(text: String, language: String) {
        val open = call.state as? LiveState.Open ?: return
        call.onSaid(now())
        sending.launch {
            runCatching { NetworkingRuntime.dtn.createMessage(bytes(open.person), text, TextLanguage.of(text, language), live = LiveTag(bytes(open.id), LiveSignal.SAY)) }
                .onFailure { mutableProblem.value = "That could not be sent. Please say it again." }
        }
    }

    private fun onMicrophone(heard: Boolean) {
        mutableSpeaking.value = heard
        CaptureSession.microphoneOpen(heard)
    }

    /** The microphone during one session. Words that come back after it belong to nobody else. */
    private class Talk(val person: String, val id: String, val language: String) : Ears.Owner {
        private fun isOpen() = (call.state as? LiveState.Open)?.let { it.person == person && it.id == id } == true

        override fun onSpeaking(speaking: Boolean) {
            // In walkie-talkie mode the button already says it.
            if (talk === this && !mutableHold.value) onMicrophone(speaking)
        }

        override fun onPieceStarted() = Unit

        override fun onPiece(text: String) {
            if (text.isNotBlank() && mutableProblem.value == NO_MEMORY) mutableProblem.value = null
            if (text.isNotBlank() && isOpen()) say(text, language)
        }

        override fun onNoMemory() {
            if (isOpen()) mutableProblem.value = NO_MEMORY
        }

        override fun onMicrophoneLost() {
            if (talk !== this) return
            talk = null
            onMicrophone(false)
            mutableProblem.value = "The microphone stopped. Another app may be using it."
        }
    }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private const val HOLD = "hold_to_talk"
    private const val NO_MEMORY = "Not enough free memory for speech right now. You can listen, but not talk."
}
