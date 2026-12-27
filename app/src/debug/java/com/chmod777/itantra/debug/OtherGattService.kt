package com.chmod777.itantra.debug

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * DEBUG BUILDS ONLY. A second GATT server beside iTantra's, like the ones Android opens for headphones
 * and other devices. Adding or removing its service makes Android tell every connected phone that the
 * list of services has changed.
 */
@SuppressLint("MissingPermission")
object OtherGattService {
    private var server: BluetoothGattServer? = null

    suspend fun set(context: Context, on: Boolean): Boolean {
        server?.let {
            it.clearServices()
            it.close()
        }
        server = null
        if (!on) return true
        val added = CompletableDeferred<Boolean>()
        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) { added.complete(status == BluetoothGatt.GATT_SUCCESS) }
        }
        val opened = context.getSystemService(BluetoothManager::class.java)?.openGattServer(context, callback) ?: return false
        server = opened
        val service = BluetoothGattService(UUID.randomUUID(), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(UUID.randomUUID(), BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        return opened.addService(service) && withTimeoutOrNull(5_000) { added.await() } == true
    }
}
