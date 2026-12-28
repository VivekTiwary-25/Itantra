package com.chmod777.itantra.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.SosLight
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The light of a first responder's alarm: the screen of [SosAlertActivity] and the flashlight, in one rhythm.
 * The alarm itself never waits for it and never depends on it.
 */
object SosFlash {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val light = SosLight(PlanConfig.DEFAULT, SystemClock::elapsedRealtime)
    private var job: Job? = null
    private val mutableScreen = MutableStateFlow(false)
    /** The screen is bright right now. */
    val screen: StateFlow<Boolean> = mutableScreen

    @Synchronized
    fun start(context: Context, forMs: Long) {
        val before = job
        job = scope.launch {
            before?.cancelAndJoin()
            val (torch, state) = Torch.find(context.applicationContext)
            NetworkingRuntime.metrics.record("sos_light", mapOf("state" to state))
            torch?.let { remember(context, it.id) }
            try {
                light.flash(forMs) { on ->
                    mutableScreen.value = on
                    torch?.set(on)
                }
            } finally {
                if (torch?.set(false) == true) remember(context, null)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
    }

    /**
     * Android switches a flashlight off when the app that switched it on dies. In case a phone does not,
     * the app does it when it starts again, but only if it was its own light.
     */
    fun cleanUp(context: Context) {
        val left = prefs(context).getString(LIT, null) ?: return
        scope.launch { if (Torch(manager(context) ?: return@launch, left).set(false)) remember(context, null) }
    }

    /** On disk before the light goes on. */
    private fun remember(context: Context, cameraId: String?) { prefs(context).edit().putString(LIT, cameraId).commit() }
    private fun prefs(context: Context) = context.getSharedPreferences("sos_light", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(CameraManager::class.java)
    private const val LIT = "lit"

    private class Torch(private val manager: CameraManager, val id: String) {
        /** False when the phone refused, for example because the camera is in use. */
        fun set(on: Boolean) = runCatching { manager.setTorchMode(id, on) }.isSuccess

        companion object {
            /** Null with the reason. A flashlight that is on already belongs to the user, who may need it to see. */
            suspend fun find(context: Context): Pair<Torch?, String> {
                val manager = manager(context) ?: return null to "no flashlight"
                val id = runCatching {
                    manager.cameraIdList.map { it to manager.getCameraCharacteristics(it) }
                        .filter { (_, about) -> about.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                        .minByOrNull { (_, about) -> if (about.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) 0 else 1 }?.first
                }.getOrNull() ?: return null to "no flashlight"
                val said = CompletableDeferred<String>()
                val callback = object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { if (cameraId == id) said.complete(if (enabled) "flashlight already on" else FREE) }
                    override fun onTorchModeUnavailable(cameraId: String) { if (cameraId == id) said.complete("flashlight busy") }
                }
                val state = runCatching {
                    manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
                    withTimeoutOrNull(ASK_MS) { said.await() } ?: FREE
                }.getOrDefault("flashlight busy")
                runCatching { manager.unregisterTorchCallback(callback) }
                return (if (state == FREE) Torch(manager, id) else null) to state
            }

            private const val FREE = "flashlight"
            private const val ASK_MS = 500L
        }
    }
}
