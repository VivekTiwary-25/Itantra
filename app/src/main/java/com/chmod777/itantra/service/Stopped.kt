package com.chmod777.itantra.service

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.chmod777.itantra.rules.StoppedNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Notices that the phone had stopped iTantra while it was on. [StoppedNotice] decides, this asks Android. */
object Stopped {
    private val mutableGap = MutableStateFlow<StoppedNotice.Gap?>(null)
    val gap: StateFlow<StoppedNotice.Gap?> = mutableGap
    private var asked = false

    /** Once in the life of a process, at the first moment that iTantra can receive again. */
    @Synchronized
    internal fun onServiceUp(context: Context) {
        val prefs = prefs(context)
        val wasOn = prefs.getBoolean(ON, false)
        val lastUp = prefs.getLong(LAST_UP, Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        prefs.edit().putBoolean(ON, true).apply { if (!asked) putLong(LAST_UP, now) }.apply()
        if (asked) return
        asked = true
        // Older Android versions do not say why or when an app ended.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val last = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
        }.getOrNull()
        val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        mutableGap.value = StoppedNotice.gap(last?.timestamp, wasOn, lastUp, now, now - SystemClock.elapsedRealtime(), updated)
        mutableGap.value?.let {
            NetworkingRuntime.metrics.record("was_stopped", mapOf("for_ms" to it.untilMs - it.fromMs, "reason" to last?.reason, "how" to last?.description?.take(120)))
        }
    }

    internal fun onSwitchedOff(context: Context) = prefs(context).edit().putBoolean(ON, false).apply()

    fun seen() { mutableGap.value = null }

    private fun prefs(context: Context) = context.getSharedPreferences("stopped", Context.MODE_PRIVATE)
    private const val ON = "on"
    private const val LAST_UP = "last_up"
}
