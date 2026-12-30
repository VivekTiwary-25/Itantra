package com.chmod777.itantra.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.transport.LinkRole
import com.chmod777.itantra.transport.PeerLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * The single iTantra GATT service (spec §7):
 * `ClientToServer` WRITE (with response) and `ServerToClient` INDICATE + CCCD.
 *
 * Each connecting central gets a [BleGattServerLink]; it becomes READY after the
 * central enables indications and the HELLO exchange completes.
 */
@SuppressLint("MissingPermission")
class BleGattServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val config: ProtocolConfig,
    private val clock: DtnClock,
    private val metrics: MetricsSink,
    private val localShortId: () -> ByteArray,
    private val onLinkReady: (BleGattServerLink) -> Unit,
) {
    @Volatile private var server: BluetoothGattServer? = null
    private var serverToClient: BluetoothGattCharacteristic? = null
    private val links = ConcurrentHashMap<String, BleGattServerLink>()
    /** A new one for each try, because it can be answered only once. */
    @Volatile private var serviceAdded = CompletableDeferred<Boolean>()
    /** Held while the server is opened or closed, so that none is left open after [stop]. */
    private val opening = Any()
    private var stopped = false

    /** READY links only. Pending entries may be phantoms (see onConnectionStateChange). */
    val activeLinkCount: Int get() = links.values.count { it.state == PeerLink.State.READY }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            serviceAdded.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val key = device.address
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (activeLinkCount >= config.maxLinks) {
                        metrics.record("gatt_server_reject", mapOf("cause" to "link limit"))
                        server?.cancelConnection(device)
                        return
                    }
                    val link = BleGattServerLink(this@BleGattServer, device, localShortId(), config, clock, metrics)
                    links.put(key, link)?.let { old -> scope.launch { old.close() } }
                    link.onCentralConnected()
                    // Android reports every LE connection to this phone here, including the one this
                    // phone opened itself as a GATT client. Such a "central" never enables indications.
                    // Forget it after the setup timeout WITHOUT cancelling the shared connection.
                    scope.launch {
                        kotlinx.coroutines.delay(config.linkSetupTimeoutMs)
                        if (link.state == PeerLink.State.CONNECTING && links.remove(key, link)) link.detachUnused()
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> links.remove(key)?.onDisconnected("central disconnected status=$status")
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            links[device.address]?.onMtu(mtu)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val link = links[device.address]
            val acceptable = link != null && characteristic.uuid == GattProfile.CLIENT_TO_SERVER_UUID && !preparedWrite && offset == 0 && value != null
            if (responseNeeded) {
                server?.sendResponse(device, requestId, if (acceptable) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
            }
            if (acceptable) link!!.onClientWrite(value!!.copyOf())
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val isCccd = descriptor.uuid == GattProfile.CCCD_UUID && descriptor.characteristic.uuid == GattProfile.SERVER_TO_CLIENT_UUID
            if (responseNeeded) server?.sendResponse(device, requestId, if (isCccd) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, null)
            if (isCccd && value != null && value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)) {
                val existing = links[device.address]
                val link = if (existing == null || existing.handshakeStarted) {
                    // A client subscribing again is a new client session. Android reuses the LE
                    // connection, so no new STATE_CONNECTED arrives and any existing entry is stale.
                    BleGattServerLink(this@BleGattServer, device, localShortId(), config, clock, metrics).also { fresh ->
                        links[device.address] = fresh
                        fresh.onCentralConnected()
                        existing?.let { stale -> scope.launch { stale.detachUnused("superseded by a new client subscription") } }
                    }
                } else {
                    existing
                }
                scope.launch { link.onIndicationsEnabled() }
            }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        }

        override fun onPhyUpdate(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
            links[device.address]?.onPhy(txPhy, rxPhy, status, asked = false)
        }

        override fun onPhyRead(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
            links[device.address]?.onPhy(txPhy, rxPhy, status, asked = true)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            links[device.address]?.onIndicationSent(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    /** Opens the server and registers the service. Returns false if Android refused. Then it can be called again. */
    suspend fun start(): Boolean {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return false
        val added = CompletableDeferred<Boolean>()
        serviceAdded = added
        val opened = synchronized(opening) {
            if (stopped) null else manager.openGattServer(context, callback)?.also { server = it }
        } ?: return false
        var ok = false
        try {
            ok = addService(opened, added)
        } finally {
            if (!ok) closeHalfOpened(opened)
        }
        return ok
    }

    /** Otherwise the next try would stand beside this one. Connections as such are left alone: this phone may have made them. */
    private fun closeHalfOpened(opened: BluetoothGattServer) {
        synchronized(opening) {
            if (server === opened) {
                server = null
                links.values.toList().forEach { it.detachUnused("the server did not open") }
                links.clear()
            }
            runCatching { opened.clearServices() }
            runCatching { opened.close() }
        }
    }

    private suspend fun addService(opened: BluetoothGattServer, added: CompletableDeferred<Boolean>): Boolean {
        val service = BluetoothGattService(GattProfile.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                GattProfile.CLIENT_TO_SERVER_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            ),
        )
        val s2c = BluetoothGattCharacteristic(
            GattProfile.SERVER_TO_CLIENT_UUID,
            BluetoothGattCharacteristic.PROPERTY_INDICATE,
            0,
        )
        s2c.addDescriptor(
            BluetoothGattDescriptor(GattProfile.CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE),
        )
        service.addCharacteristic(s2c)
        serverToClient = service.getCharacteristic(GattProfile.SERVER_TO_CLIENT_UUID)
        if (!opened.addService(service)) return false
        val ok = try {
            withTimeout(config.gattOperationTimeoutMs) { added.await() }
        } catch (_: TimeoutCancellationException) {
            false
        }
        metrics.record("gatt_server_started", mapOf("ok" to ok))
        return ok
    }

    internal fun indicate(device: BluetoothDevice, fragment: ByteArray): Boolean {
        val s = server ?: return false
        val characteristic = serverToClient ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            s.notifyCharacteristicChanged(device, characteristic, true, fragment) == BluetoothStatusCodes.SUCCESS
        } else {
            // Pre-33 the value lives on the shared characteristic object, so serialise across devices.
            synchronized(characteristic) {
                @Suppress("DEPRECATION")
                characteristic.value = fragment
                @Suppress("DEPRECATION")
                s.notifyCharacteristicChanged(device, characteristic, true)
            }
        }
    }

    /** Only the device's current link may tear down the connection; a superseded link just goes away. */
    internal fun disconnect(link: BleGattServerLink, device: BluetoothDevice) {
        val current = links[device.address]
        if (current != null && current !== link) return
        links.remove(device.address, link)
        runCatching { server?.cancelConnection(device) }
    }

    internal fun askPhy(device: BluetoothDevice, coded: Boolean) {
        val mask = if (coded) BluetoothDevice.PHY_LE_CODED_MASK else BluetoothDevice.PHY_LE_1M_MASK or BluetoothDevice.PHY_LE_2M_MASK
        server?.setPreferredPhy(device, mask, mask, if (coded) BluetoothDevice.PHY_OPTION_S8 else BluetoothDevice.PHY_OPTION_NO_PREFERRED)
    }

    internal fun readPhy(device: BluetoothDevice) { server?.readPhy(device) }

    internal fun linkReady(link: BleGattServerLink) = onLinkReady(link)

    fun sweep() = links.values.forEach { it.sweepReassembly() }

    fun stop() {
        links.values.forEach { link -> scope.launch { link.close() } }
        links.clear()
        synchronized(opening) {
            stopped = true
            runCatching { server?.clearServices() }
            runCatching { server?.close() }
            server = null
        }
    }
}

/** Server-side end of a link. Writes are indications, confirmed by `onNotificationSent`. */
@SuppressLint("MissingPermission")
class BleGattServerLink internal constructor(
    private val owner: BleGattServer,
    private val device: BluetoothDevice,
    localShortId: ByteArray,
    config: ProtocolConfig,
    clock: DtnClock,
    metrics: MetricsSink,
) : BleGattLinkCore(LinkRole.RESPONDER, config, clock, metrics, localShortId, initialPeerShortId = null) {

    @Volatile private var readying = false

    /** True once this link has started its HELLO exchange (a CCCD enable was seen). */
    internal val handshakeStarted: Boolean get() = readying

    @Volatile private var detached = false

    /** Drops a never-used server entry without touching the underlying LE connection. */
    override fun closeKeepingConnection() = detachUnused("dropped as duplicate")

    internal fun detachUnused(reason: String = "central never enabled indications") {
        detached = true
        mark("server_link_unused_detached", mapOf("cause" to reason))
        onTransportDisconnected(reason, broke = false)
    }

    /** Link-layer address, used only inside `transport/ble` to avoid duplicate links. */
    internal val deviceAddress: String get() = device.address

    internal fun onCentralConnected() {
        mutableState.value = PeerLink.State.CONNECTING
        mark("gatt_server_central_connected")
    }

    internal fun onMtu(mtu: Int) {
        attMtu = mtu
        mark("mtu_result", mapOf("mtu" to mtu, "status" to 0))
    }

    internal fun onClientWrite(value: ByteArray) = onFragmentReceived(value)
    internal fun onIndicationSent(success: Boolean) = onFragmentWriteComplete(success)
    internal fun onDisconnected(reason: String) = onTransportDisconnected(reason)

    internal suspend fun onIndicationsEnabled() {
        if (readying) return
        readying = true
        mark("cccd_ready")
        try {
            completeHelloAndBecomeReady()
            owner.linkReady(this)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failAndClose("server setup failed: ${e.message}")
        }
    }

    internal fun onPhy(tx: Int, rx: Int, status: Int, asked: Boolean) = onPhyReported(tx, rx, status, asked)
    override fun askPhy(coded: Boolean) = owner.askPhy(device, coded)
    override fun readPhy() = owner.readPhy(device)

    /** The central initiates; the server side never calls connect(). */
    override suspend fun connect() = Unit

    override fun startFragmentWrite(fragment: ByteArray): Boolean = owner.indicate(device, fragment)

    override fun releaseTransport() {
        if (!detached) owner.disconnect(this, device)
    }
}
