package com.chmod777.itantra.service

import android.content.Context
import android.os.PowerManager

/**
 * With the screen off Android stops the processor between Bluetooth events, and every timer with
 * it. While someone's alarm repeats, an SOS is open or two people talk, the phone has to stay awake.
 */
internal object Awake {
    private val reasons = HashSet<String>()
    private var lock: PowerManager.WakeLock? = null

    fun init(context: Context) {
        lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "itantra:working").apply { setReferenceCounted(false) }
    }

    /** Android lets go of it by itself if the app dies. */
    @Synchronized
    fun hold(reason: String, on: Boolean) {
        val before = reasons.isNotEmpty()
        if (on) reasons += reason else reasons -= reason
        if (before == reasons.isNotEmpty()) return
        lock?.let { if (reasons.isNotEmpty()) @Suppress("WakelockTimeout") it.acquire() else it.release() }
    }
}
