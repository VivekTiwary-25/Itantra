package com.chmod777.itantra.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.chmod777.itantra.crypto.NoiseStaticKey
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.dtn.BundleOrigin
import com.chmod777.itantra.dtn.DeliveryState
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.dtn.DtnEvent
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.dtn.sqlite.NetDatabase
import com.chmod777.itantra.identity.KeyManager
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.live.LivePartner
import com.chmod777.itantra.metrics.BenchmarkRunner
import com.chmod777.itantra.metrics.JsonlMetricsRecorder
import com.chmod777.itantra.metrics.ProbeService
import com.chmod777.itantra.people.BlockTags
import com.chmod777.itantra.people.PeopleManager
import com.chmod777.itantra.protocol.LinkFrame
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.rules.Carry
import com.chmod777.itantra.rules.CarryRules
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.rules.MessageCount
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.PartnerSearch
import com.chmod777.itantra.rules.RadioAction
import com.chmod777.itantra.rules.RangeFacts
import com.chmod777.itantra.rules.RangeLog
import com.chmod777.itantra.rules.SentMessage
import com.chmod777.itantra.rules.RadioPlan
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.session.NetworkingCore
import com.chmod777.itantra.session.PeerCapabilities
import com.chmod777.itantra.session.signalIdHex
import com.chmod777.itantra.sos.SosManager
import com.chmod777.itantra.sos.SosPeople
import com.chmod777.itantra.sos.SosRadio
import com.chmod777.itantra.transport.BluetoothPermissions
import com.chmod777.itantra.transport.ble.BleLinkManager
import com.chmod777.itantra.transport.ble.longRangeSupport
import com.chmod777.itantra.transport.rfcomm.RfcommLinkConnector
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Android clocks (spec §30, audit #8). */
class AndroidDtnClock(private val context: Context) : DtnClock {
    override fun elapsedMs() = SystemClock.elapsedRealtime()
    override fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
    override fun wallMs() = System.currentTimeMillis()
    override fun monotonicNs() = SystemClock.elapsedRealtimeNanos()
}

/** A connected phone, for the page "Experimental". [nodeIdHex] is null until a message went straight from one to the other. */
class ConnectedPhone(val linkId: String, val nodeIdHex: String?, val heardAgoMs: Long?, val facts: RangeFacts)

/**
 * One stretch of Bluetooth being on: links and the hop-secure core on top of them. Thrown away when
 * Bluetooth goes off. Messages, contacts and SOS belong to [NetworkingRuntime] and carry on.
 */
class RadioSession(
    private val app: Context,
    parentScope: CoroutineScope,
    val config: ProtocolConfig,
    clock: DtnClock,
    private val metrics: JsonlMetricsRecorder,
    private val dtn: DtnNode,
    private val sos: SosManager,
    private val people: PeopleManager,
    staticKey: NoiseStaticKey,
) {
    // Radio-facing background work must never take the whole app down: a send on a dying link
    // crashed the process in the two-phone test.
    val scope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) +
            CoroutineExceptionHandler { _, e -> metrics.record("uncaught_coroutine_exception", mapOf("type" to e.javaClass.simpleName, "cause" to e.message)) },
    )
    lateinit var core: NetworkingCore
        private set
    val probes = ProbeService(clock, metrics, config) { core.sessionHandles() }
    val ble = BleLinkManager(app, scope, config, clock, metrics) { link -> core.attach(link) }
    val rfcomm = RfcommLinkConnector(app, scope, config, metrics) { link -> core.attach(link) }
    val benchmark = BenchmarkRunner(probes, metrics.file.parentFile!!, metrics.deviceLabel, metrics.runId)

    init {
        core = NetworkingCore(scope, dtn, config, clock, metrics, listOf(probes, sos, people), staticKey, capabilities()) {
            !PlanConfig.DEFAULT.passEnforcement || it in people.realAppSessions.value
        }
    }

    suspend fun start() {
        core.start()
        tellNearbyPhones()
        ble.setLongRange(Experiments.longRange.on.value)
        ble.setHighPower(Experiments.highPower.on.value)
        scope.launch { Experiments.highPower.on.collect { ble.setHighPower(it) } }
        ble.start()
        rfcomm.listen()
        scope.launch { sos.signal.collect { tellNearbyPhones() } }
        scope.launch {
            Experiments.longRange.on.collect {
                // First what this phone says of itself in the next handshake, then the connections that need a new one.
                core.localCapabilities = capabilities()
                ble.setLongRange(it)
            }
        }
        scope.launch {
            dtn.events.collect {
                when (it) {
                    is DtnEvent.MessageDelivered -> it.directPeer?.let { key -> heardFrom(it.from, key) }
                    is DtnEvent.LiveSignalled -> it.directPeer?.let { key -> heardFrom(it.from, key) }
                    is DtnEvent.HandedOver -> owners[it.sessionKey] = it.recipientNodeIdHex
                    is DtnEvent.OutgoingStateChanged, DtnEvent.StoreChanged -> sentMessages = null
                    else -> Unit
                }
            }
        }
        scope.launch {
            // Listening costs the most battery, so it is only brisk while there is something to hand over.
            while (isActive) {
                val carry = NetworkingRuntime.checkCarry()
                // With a low battery only this phone's own messages are worth the extra listening.
                ble.busy = NetworkingRuntime.appOpen || dtn.storedBundles().any { carry == Carry.YES || it.origin == BundleOrigin.LOCAL }
                runCatching { noteRange() }
                delay(BUSY_CHECK_MS)
            }
        }
        scope.launch { sos.incomingOffers.map { sos.helpingSomeone }.distinctUntilChanged().collect { tellNearbyPhones() } }
    }

    private fun heardFrom(contact: TrustedContact, sessionKey: String) {
        owners[sessionKey] = contact.nodeId.toHex()
        people.onHeardFrom(contact, sessionKey)
    }

    /** By connection: whose phone it is. Only for showing. */
    private val owners = ConcurrentHashMap<String, String>()
    /** Read again only after something changed. */
    @Volatile private var sentMessages: Map<String, List<SentMessage>>? = null
    private val rangeLog = RangeLog()

    fun connectedPhones(): List<ConnectedPhone> {
        val sent = sentMessages ?: dtn.outgoingMessages().groupBy({ it.recipientNodeId.toHex() }) {
            SentMessage(
                it.createdWallMs,
                when (it.state) {
                    DeliveryState.DELIVERED -> SentMessage.State.ARRIVED
                    DeliveryState.QUEUED, DeliveryState.RELAYED -> SentMessage.State.WAITING
                    DeliveryState.EXPIRED, DeliveryState.UNKNOWN -> SentMessage.State.GIVEN_UP
                },
            )
        }.also { sentMessages = it }
        return core.sessionHandles().map { handle ->
            val owner = owners[handle.peerSessionKey]
            val heard = ble.heard(handle.signalIdHex)
            val counts = owner?.let { MessageCount.of(sent[it].orEmpty(), Experiments.countingSinceWallMs) }
            ConnectedPhone(handle.linkId, owner, heard?.lastSeenAgoMs, RangeFacts(handle.phy, heard?.rssi, counts))
        }
    }

    private fun noteRange() {
        val phones = connectedPhones()
        rangeLog.keepOnly(phones.map { it.linkId }.toSet())
        phones.filter { rangeLog.isNews(it.linkId, it.facts, SystemClock.elapsedRealtime()) }.forEach { phone ->
            val counts = phone.facts.messages
            metrics.record(
                "link_state",
                mapOf("link" to phone.linkId, "phy" to phone.facts.phy.name, "rssi" to phone.facts.signalDbm, "heard_ago_ms" to phone.heardAgoMs) +
                    if (counts == null) emptyMap() else mapOf("sent" to counts.sent, "arrived" to counts.arrived, "waiting" to counts.waiting),
            )
        }
    }

    /** After a change of the user's own choice, or of their own SOS. */
    fun tellNearbyPhones() {
        core.localCapabilities = capabilities()
        ble.setSignal(sos.signal.value, sos.receiving, sos.helpingSomeone)
    }

    fun stop() {
        core.stop()
        ble.stop()
        rfcomm.stop()
        scope.cancel()
    }

    private companion object { const val BUSY_CHECK_MS = 5_000L }

    private fun capabilities() = PeerCapabilities(config.protocolMajor, PeerCapabilities.FLAG_DTN_RELAY or PeerCapabilities.flagsFor(sos.receiving) or longRangeFlag())

    private fun longRangeFlag() = if (Experiments.longRange.on.value && longRangeSupport(app) == LongRangeSupport.YES) PeerCapabilities.FLAG_LONG_RANGE else 0
}

/**
 * Everything that lives as long as the app does: identity, contacts, messages, SOS, and the one
 * place that decides whether Bluetooth work should be running.
 */
object NetworkingRuntime {
    val config: ProtocolConfig = ProtocolConfig.DEFAULT
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e ->
                if (initialized) metrics.record("uncaught_coroutine_exception", mapOf("type" to e.javaClass.simpleName, "cause" to e.message))
            },
    )

    private var initialized = false
    lateinit var clock: AndroidDtnClock
        private set
    lateinit var keyManager: KeyManager
        private set
    lateinit var database: NetDatabase
        private set
    lateinit var dtn: DtnNode
        private set
    lateinit var metrics: JsonlMetricsRecorder
        private set
    lateinit var benchDirectory: File
        private set

    private val mutableIdentity = MutableStateFlow<LocalIdentity?>(null)
    val identity: StateFlow<LocalIdentity?> = mutableIdentity

    private val mutableStatus = MutableStateFlow(RadioStatus.OFF_BY_USER)
    /** Why the radio is, or is not, running. */
    val radioStatus: StateFlow<RadioStatus> = mutableStatus

    private val mutableSession = MutableStateFlow<RadioSession?>(null)
    val session: StateFlow<RadioSession?> = mutableSession

    private val mutableReceiving = MutableStateFlow(SosReceiving.NORMAL)
    val receiving: StateFlow<SosReceiving> = mutableReceiving

    lateinit var sos: SosManager
        private set
    lateinit var people: PeopleManager
        private set
    lateinit var pass: PhonePass
        private set
    private lateinit var app: Context
    private val radioLock = Mutex()
    /** Fresh every time the radio starts, except during an SOS, so that both sides find each other again. */
    private var staticKey = NoiseStaticKey.generate()

    /** Someone is looking at the app. */
    @Volatile var appOpen = false

    private var sweepJob: Job? = null
    private lateinit var prefs: android.content.SharedPreferences

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        app = context.applicationContext
        clock = AndroidDtnClock(app)
        prefs = app.getSharedPreferences("itantra_networking", Context.MODE_PRIVATE)
        Experiments.init(app)
        mutableReceiving.value = SosReceiving.entries.firstOrNull { it.name == prefs.getString(KEY_RECEIVING, null) } ?: SosReceiving.NORMAL
        keyManager = KeyManager(app)
        val loaded = keyManager.loadOrCreate(defaultDisplayName = "iTantra user")
        mutableIdentity.value = loaded
        database = NetDatabase(app, config)
        dtn = DtnNode(loaded, database, database, clock, config)
        benchDirectory = File(app.getExternalFilesDir(null) ?: app.filesDir, "bench")
        val runId = "${System.currentTimeMillis()}-${Primitives.randomBytes(2).toHex()}"
        metrics = JsonlMetricsRecorder(benchDirectory, deviceLabel(), runId, clock)
        Thread.setDefaultUncaughtExceptionHandler(CrashNote(Thread.getDefaultUncaughtExceptionHandler()))
        Thread({ runCatching { JsonlMetricsRecorder.deleteOlderThan(benchDirectory, clock.wallMs() - PlanConfig().eventFilesKeptMs) } }, "itantra-old-events").start()
        metrics.record("runtime_init", mapOf("sdk" to Build.VERSION.SDK_INT, "key_protection" to keyManager.wrappingKeySecurity))
        Experiments.noteAll()
        pass = PhonePass(app)
        val tags = BlockTags(phoneId(), keyManager.blockKeySeed())
        people = PeopleManager(
            scope, clock, metrics, radio, { mutableIdentity.value!! }, { mutableSession.value?.ble?.shortId ?: ByteArray(LinkFrame.SHORT_ID_BYTES) },
            database, database, tags, pass, PassIssuers.check(),
        )
        sos = SosManager(scope, clock, config, metrics, radio, database, people = forSos(tags)).also { it.receiving = receiving.value }
        initialized = true
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = refreshRadio()
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED, // Sent by the Bluetooth app, which is not "the system" on every phone.
        )
        scope.launch { people.wants.collect { applyNeeds() } }
        scope.launch { people.blocksChanged.collect { sos.onBlocksChanged() } }
        // Startup sweep re-bases bundle ages onto the current boot before anything routes (audit #8).
        sweepJob = scope.launch {
            while (isActive) {
                runCatching { dtn.sweep() }.onFailure { metrics.record("sweep_failed", mapOf("cause" to it.message)) }
                delay(config.expirySweepIntervalMs)
            }
        }
    }

    private val carryRules = CarryRules(PlanConfig.DEFAULT)

    /** Other people's messages are the first thing to give up when battery or space runs low. */
    internal fun checkCarry(): Carry {
        val battery = app.getSystemService(BatteryManager::class.java)
        val percent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 }
        return carryRules.decide(percent, battery?.isCharging == true, app.filesDir.usableSpace).also(dtn::setCarry)
    }

    /** Survives clearing the app's data and reinstalling it, but not a factory reset or another signing key. */
    @SuppressLint("HardwareIds")
    private fun phoneId(): ByteArray? = Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID)?.toByteArray()

    private fun forSos(tags: BlockTags) = object : SosPeople {
        override fun keyFor(channel: ByteArray) = tags.keyFor(channel)
        override fun tagFor(receiver: ByteArray, signature: ByteArray, channel: ByteArray) = tags.tagFor(receiver, signature, channel)
        override fun isBlocked(tagHex: String) = database.blocksSos(tagHex)
        override fun isRealApp(sessionKey: String) = sessionKey in people.realAppSessions.value
    }

    /** False when that phone gave nothing to recognise it by: then only this one SOS is hidden. */
    fun blockSos(sosIdHex: String): Boolean {
        val tag = sos.incomingOffers.value.firstOrNull { it.sosIdHex == sosIdHex }?.personKey
        sos.hideBlocked(sosIdHex)
        if (tag == null) return false
        people.blockPhone(tag)
        sos.onBlocksChanged()
        return true
    }

    fun blockContact(nodeIdHex: String, alsoSos: Boolean = true) {
        AlertCenter.onPersonGone(nodeIdHex)
        people.blockContact(nodeIdHex, alsoSos)
        sos.onBlocksChanged()
    }

    fun setBlocksSos(id: String, on: Boolean) {
        database.setBlocksSos(id, on)
        sos.onBlocksChanged()
    }

    fun unblock(id: String) {
        people.unblock(id)
        sos.onBlocksChanged()
    }

    fun renameSelf(displayName: String) {
        val current = mutableIdentity.value ?: return
        mutableIdentity.value = keyManager.rename(current, displayName)
    }

    fun setReceiving(choice: SosReceiving) {
        mutableReceiving.value = choice
        prefs.edit().putString(KEY_RECEIVING, choice.name).apply()
        sos.receiving = choice
        mutableSession.value?.tellNearbyPhones()
    }

    /** The one off switch. */
    fun setWanted(on: Boolean) {
        prefs.edit().putBoolean(KEY_WANTED, on).apply()
        refreshRadio()
    }

    /** Works out afresh whether the radio should run. Call it after anything that may have changed that. */
    fun refreshRadio(startService: Boolean = true) {
        if (!initialized) return
        val status = currentStatus()
        val before = mutableStatus.value
        mutableStatus.value = status
        if (status != before) metrics.record("radio_status", mapOf("status" to status.name))
        if (startService && RadioPlan.serviceNeeded(status)) {
            // Android refuses this from the background in a few cases. The radio still runs while the app lives.
            runCatching { MeshService.start(app) }.onFailure { metrics.record("service_refused", mapOf("cause" to it.javaClass.simpleName)) }
        }
        scope.launch { applyRadio() }
    }

    private fun currentStatus() = RadioPlan.status(
        wanted = prefs.getBoolean(KEY_WANTED, true),
        permitted = BluetoothPermissions.areGranted(app),
        bluetoothOn = app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true,
    )

    private suspend fun applyRadio() = radioLock.withLock {
        // Asked again in here: several changes can arrive while an earlier one is still being carried out.
        when (RadioPlan.action(currentStatus(), running = mutableSession.value != null)) {
            RadioAction.NONE -> Unit
            RadioAction.STOP -> stopSession()
            RadioAction.START -> {
                if (sos.outgoing.value == null && !sos.helpingSomeone) staticKey = NoiseStaticKey.generate()
                val session = RadioSession(app, scope, config, clock, metrics, dtn, sos, people, staticKey)
                mutableSession.value = session
                try {
                    session.start()
                    session.core.inLiveSession = live
                    applyNeeds()
                    // The code on the screen names this phone's place in the air, which is new now.
                    if (people.code.value != null) people.startShowing()
                    metrics.record("radio_on", emptyMap())
                } catch (e: Exception) {
                    metrics.record("radio_start_failed", mapOf("cause" to e.message))
                    stopSession()
                    scope.launch {
                        delay(RETRY_MS)
                        refreshRadio()
                    }
                }
            }
        }
    }

    private fun stopSession() {
        mutableSession.value?.stop()
        mutableSession.value = null
        metrics.record("radio_off", emptyMap())
    }

    /** What SOS sees of Bluetooth. With the radio off that is nothing at all, and SOS waits. */
    private val radio = object : SosRadio {
        override fun nearby() = mutableSession.value?.ble?.nearby().orEmpty()
        override fun sessions() = mutableSession.value?.core?.sessionHandles().orEmpty()
        override fun setNeeds(connectTo: Set<String>, keep: Set<String>) {
            sosNeeds = connectTo to keep
            applyNeeds()
        }
    }

    /** This phone's name in the air as it is now, or null with the radio off. */
    fun phoneInTheAir(): ByteArray? = mutableSession.value?.ble?.shortId

    /**
     * The connection to the person in the live session stays open, and is made again when it breaks.
     * [announced] is the name their phone gave itself, for as long as there is no connection to it.
     * Only a connection that has shown to be theirs is protected.
     */
    fun setLivePartner(sessionKey: String?, announced: String?, talking: Boolean, calling: Boolean) {
        live = talking
        val core = mutableSession.value?.core
        core?.inLiveSession = talking
        val next = LivePartner.next(livePartner, sessionKey != null, sessionKey?.let { core?.session(it) }?.peerShortIdHex, announced)
        val visits = if (calling && next.connectTo == null) lookForPartner() else emptySet<String>().also { search.stop() }
        if (next == livePartner && visits == partnerVisits) return
        livePartner = next
        partnerVisits = visits
        applyNeeds()
    }

    /** Nobody is visited for a call while someone near needs help: they get the places. */
    private fun lookForPartner(): Set<String> {
        val session = mutableSession.value ?: return emptySet()
        if (sosNeeds.first.isNotEmpty() || sosNeeds.second.isNotEmpty()) return emptySet()
        val connected = session.core.sessionHandles().map { it.peerShortIdHex.substringBefore('~') }.toSet()
        return search.next(session.ble.nearby().filter { it.shortIdHex !in connected }.associate { it.shortIdHex to it.signalDbm }, SystemClock.elapsedRealtime())
    }

    private val search = PartnerSearch(PlanConfig.DEFAULT)
    @Volatile private var partnerVisits = emptySet<String>()
    @Volatile private var live = false
    @Volatile private var livePartner = LivePartner()
    @Volatile private var sosNeeds = emptySet<String>() to emptySet<String>()

    private fun applyNeeds() {
        val (connectTo, keep) = sosNeeds
        mutableSession.value?.ble?.setNeeds(connectTo + people.wants.value + setOfNotNull(livePartner.connectTo) + partnerVisits, keep + setOfNotNull(livePartner.keep))
    }

    private fun deviceLabel(): String = "${Build.MODEL.replace(' ', '_')}-${Primitives.randomBytes(2).toHex()}"

    private const val KEY_RECEIVING = "sos_receiving"
    private const val KEY_WANTED = "itantra_on"
    private const val RETRY_MS = 10_000L
}
