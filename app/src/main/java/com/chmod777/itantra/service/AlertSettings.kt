package com.chmod777.itantra.service

import android.content.Context
import com.chmod777.itantra.rules.AutoSend
import com.chmod777.itantra.rules.ClockStyle
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.rules.DayWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the user chose about sounds and about sending by itself. Kept beside the contacts, because it is about this phone only. */
class AlertSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("alert_settings", Context.MODE_PRIVATE)
    private val mutableQuiet = MutableStateFlow(window(prefs.getString(QUIET, null)))
    val quietHours: StateFlow<DayWindow?> = mutableQuiet

    fun setQuietHours(window: DayWindow?) {
        prefs.edit().putString(QUIET, text(window)).apply()
        mutableQuiet.value = window
    }

    private val mutableClock = MutableStateFlow(ClockStyle.entries.firstOrNull { it.name == prefs.getString(CLOCK, null) } ?: ClockStyle.PHONE)
    val clockStyle: StateFlow<ClockStyle> = mutableClock

    fun setClockStyle(style: ClockStyle) {
        prefs.edit().putString(CLOCK, style.name).apply()
        mutableClock.value = style
    }

    /** When a dictated message goes out by itself. */
    var autoSend: AutoSend
        get() = AutoSend.entries.firstOrNull { it.name == prefs.getString(AUTO_SEND, null) } ?: AutoSend.AFTER_5
        set(value) = prefs.edit().putString(AUTO_SEND, value.name).apply()

    /** "iTantra is on" comes back by itself after it was swiped away. */
    var keepInformed: Boolean
        get() = prefs.getBoolean(KEEP_INFORMED, false)
        set(value) = prefs.edit().putBoolean(KEEP_INFORMED, value).apply()

    /** The first ring of a first responder's alarm comes with light when the phone is locked or dark. */
    var flashForSos: Boolean
        get() = prefs.getBoolean(FLASH_SOS, true)
        set(value) = prefs.edit().putBoolean(FLASH_SOS, value).apply()

    fun forContact(nodeIdHex: String): ContactAlertSettings {
        val parts = prefs.getString(CONTACT + nodeIdHex, null)?.split('|') ?: return ContactAlertSettings()
        return ContactAlertSettings(
            sound = ContactSound.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: ContactSound.CHIME,
            priorityHours = window(parts.getOrNull(1)),
            ringIfSerious = parts.getOrNull(2) == "1",
        )
    }

    fun setForContact(nodeIdHex: String, settings: ContactAlertSettings) {
        val value = listOf(settings.sound.name, text(settings.priorityHours).orEmpty(), if (settings.ringIfSerious) "1" else "0").joinToString("|")
        prefs.edit().putString(CONTACT + nodeIdHex, value).apply()
    }

    private fun text(window: DayWindow?) = window?.let { "${it.fromMinute}-${it.toMinute}" }
    private fun window(text: String?): DayWindow? {
        val (from, to) = text?.split('-')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return null
        return DayWindow(from, to)
    }

    private companion object {
        const val QUIET = "quiet_hours"
        const val AUTO_SEND = "auto_send"
        const val CLOCK = "clock_style"
        const val KEEP_INFORMED = "keep_informed"
        const val FLASH_SOS = "flash_sos"
        const val CONTACT = "contact:"
    }
}

/** Which received messages have been opened or listened to. The message tables have no column for it. */
class ReadMarks(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ui_messages", Context.MODE_PRIVATE)
    private val mutableIds = MutableStateFlow(runCatching { prefs.getStringSet(KEY, null)?.toSet() }.getOrNull().orEmpty())
    val ids: StateFlow<Set<String>> = mutableIds

    @Synchronized
    fun mark(messageIds: Collection<String>) {
        val next = mutableIds.value + messageIds
        if (next.size == mutableIds.value.size) return
        prefs.edit().putStringSet(KEY, next).apply()
        mutableIds.value = next
    }

    private companion object { const val KEY = "read_ids" }
}
