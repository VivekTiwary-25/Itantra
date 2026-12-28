package com.chmod777.itantra.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.chmod777.itantra.metrics.MetricsSink
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.rules.Pace
import com.chmod777.itantra.session.SessionFaultInjection

/** What the phone says about itself. With Bluetooth off, Android says no to everything, so that is no answer. */
fun longRangeSupport(context: Context): LongRangeSupport {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return LongRangeSupport.NO
    if (!adapter.isEnabled) return LongRangeSupport.NOT_KNOWN
    if (SessionFaultInjection.longRange == SessionFaultInjection.LongRangeFault.CANNOT) return LongRangeSupport.NO
    return if (runCatching { adapter.isLeCodedPhySupported && adapter.isLeExtendedAdvertisingSupported }.getOrDefault(false)) LongRangeSupport.YES else LongRangeSupport.NO
}

/**
 * The same signal once more, on Bluetooth's Coded PHY. It stands beside the normal one and never takes its
 * place: the normal one is started first, and when the phone has no room for both, this one goes.
 */
@SuppressLint("MissingPermission")
class LongRangeAdvertiser(private val context: Context, private val metrics: MetricsSink) {
    @Volatile var running = false
        private set
    private var callback: AdvertisingSetCallback? = null

    @Synchronized
    fun start(payload: AdvertisementPayload, pace: Pace, connectable: Boolean, highPower: Boolean) {
        stop()
        val advertiser = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser ?: return
        val cb = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) = onStarted(this, status, txPower)
        }
        callback = cb
        try {
            val how = AdvertisingSetParameters.Builder()
                .setLegacyMode(false)
                .setConnectable(connectable)
                .setScannable(false)
                .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
                .setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
                .setInterval(
                    when (pace) {
                        Pace.FAST -> AdvertisingSetParameters.INTERVAL_LOW // every 100 ms
                        Pace.MEDIUM -> AdvertisingSetParameters.INTERVAL_MEDIUM // every 250 ms
                        Pace.SLOW -> AdvertisingSetParameters.INTERVAL_HIGH // every second
                    },
                )
                .setTxPowerLevel(if (highPower) AdvertisingSetParameters.TX_POWER_HIGH else AdvertisingSetParameters.TX_POWER_MEDIUM)
                .build()
            val data = AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                .addServiceData(ParcelUuid(GattProfile.SERVICE_UUID), payload.encode()).build()
            advertiser.startAdvertisingSet(how, data, null, null, null, cb)
        } catch (e: RuntimeException) {
            // Some phones claim support and throw here. The normal signal goes on.
            callback = null
            metrics.record("long_range_signal", mapOf("ok" to false, "cause" to e.javaClass.simpleName))
        }
    }

    @Synchronized
    private fun onStarted(cb: AdvertisingSetCallback, status: Int, txPower: Int) {
        if (cb !== callback) return
        running = status == AdvertisingSetCallback.ADVERTISE_SUCCESS
        if (!running) callback = null
        metrics.record("long_range_signal", mapOf("ok" to running, "status" to status, "dbm" to txPower))
    }

    @Synchronized
    fun stop() {
        val cb = callback ?: return
        callback = null
        running = false
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(cb) }
    }
}

/** Listens for that signal. A scan of its own, so that the normal one is the same with and without it. */
@SuppressLint("MissingPermission")
class LongRangeScanner(private val context: Context, private val metrics: MetricsSink) {
    @Volatile var scanning = false
        private set
    private var callback: ScanCallback? = null

    @Synchronized
    fun start(onHit: (ScanHit) -> Unit) {
        stop()
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setServiceData(ParcelUuid(GattProfile.SERVICE_UUID), byteArrayOf(AdvertisementPayload.VERSION.toByte()), byteArrayOf(0xFF.toByte()))
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val payload = AdvertisementPayload.parse(result.scanRecord?.getServiceData(ParcelUuid(GattProfile.SERVICE_UUID))) ?: return
                // Normal signals are reported here too. The normal scan has those already.
                if (result.primaryPhy == BluetoothDevice.PHY_LE_CODED) onHit(ScanHit(result.device, payload, result.rssi, coded = true))
            }

            override fun onScanFailed(errorCode: Int) {
                scanning = false
                metrics.record("long_range_listen", mapOf("ok" to false, "code" to errorCode))
            }
        }
        try {
            // Android listens as often as the busiest of an app's scans asks for, so this one needs no pace of its own.
            // Not PHY_LE_CODED alone: with that, some phones report nothing but normal signals, and no error either.
            val how = ScanSettings.Builder().setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                .setScanMode(ScanSettings.SCAN_MODE_BALANCED).setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setReportDelay(0).build()
            callback = cb
            scanning = true
            scanner.startScan(listOf(filter), how, cb)
            metrics.record("long_range_listen", mapOf("ok" to true))
        } catch (e: RuntimeException) {
            callback = null
            scanning = false
            metrics.record("long_range_listen", mapOf("ok" to false, "cause" to e.javaClass.simpleName))
        }
    }

    @Synchronized
    fun stop() {
        val cb = callback ?: return
        callback = null
        scanning = false
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb) }
    }
}
