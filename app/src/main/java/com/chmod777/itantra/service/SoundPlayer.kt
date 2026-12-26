package com.chmod777.itantra.service

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.VolumeShaper
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.chmod777.itantra.rules.Buzz
import com.chmod777.itantra.rules.Tone

/** Plays one tone at a time with the phone's own sounds. Speech is played elsewhere. */
class SoundPlayer(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val alarmVolume = AlarmVolume(app, audio)
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)
    private var player: MediaPlayer? = null

    init {
        // If the app died in the middle of an alarm, the user's own volume comes back now.
        alarmVolume.restore()
    }

    /** [onDone] runs only when the tone ended by itself, on the main thread. */
    fun start(tone: Tone, onDone: () -> Unit) {
        stop()
        val alarm = tone == Tone.ALARM || tone == Tone.PRIORITY
        val (type, usage) = when (tone) {
            Tone.ALARM, Tone.PRIORITY -> RingtoneManager.TYPE_ALARM to AudioAttributes.USAGE_ALARM
            Tone.RING -> RingtoneManager.TYPE_RINGTONE to AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            Tone.CHIME, Tone.SPEECH -> RingtoneManager.TYPE_NOTIFICATION to AudioAttributes.USAGE_NOTIFICATION
        }
        if (alarm) {
            alarmVolume.raise()
            vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0), AudioAttributes.USAGE_ALARM)
        }
        val attributes = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        // A phone without an alarm sound of its own still has another one.
        val sources = listOf(type, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION).distinct()
            .mapNotNull { RingtoneManager.getActualDefaultRingtoneUri(app, it) ?: RingtoneManager.getDefaultUri(it) }
        for (source in sources) {
            val next = MediaPlayer()
            try {
                next.setAudioAttributes(attributes)
                next.setDataSource(app, source)
                next.isLooping = tone != Tone.CHIME
                next.setOnCompletionListener { onDone() }
                next.setOnErrorListener { _, _, _ -> onDone(); true }
                next.prepare()
                if (hushed) next.setVolume(0f, 0f)
                // Never a sudden full blast, least of all into someone's earphones.
                if (alarm) next.createVolumeShaper(GENTLE).apply(VolumeShaper.Operation.PLAY)
                next.start()
                player = next
                return
            } catch (e: Exception) {
                next.release()
                NetworkingRuntime.metrics.record("tone_failed", mapOf("tone" to tone.name, "cause" to e.javaClass.simpleName))
            }
        }
        // Nothing playable: the shaking has to do.
        if (!alarm) onDone()
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        vibrator?.cancel()
        alarmVolume.restore()
    }

    fun buzz(buzz: Buzz) = vibrate(VibrationEffect.createOneShot(if (buzz == Buzz.SHORT) 120 else 350, VibrationEffect.DEFAULT_AMPLITUDE), AudioAttributes.USAGE_NOTIFICATION)

    private fun vibrate(effect: VibrationEffect, usage: Int) {
        runCatching { @Suppress("DEPRECATION") vibrator?.vibrate(effect, AudioAttributes.Builder().setUsage(usage).build()) }
    }

    /** Ringing, or in any kind of call. Needs no permission. */
    val inCall: Boolean get() = audio.mode != AudioManager.MODE_NORMAL

    companion object {
        /** Only the tests on someone's own phone set this: everything happens as always, but nothing is heard. */
        @Volatile var hushed = false

        private val GENTLE = VolumeShaper.Configuration.Builder().setDuration(10_000).setCurve(floatArrayOf(0f, 1f), floatArrayOf(0.3f, 1f)).setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR).build()

        /** "Total silence": not even an alarm may sound, and only the user can change that. */
        fun totalSilence(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
    }
}

/**
 * An alarm always rings equally loud, whatever the alarm volume was. The old volume is written down
 * before it is touched, so that it can be put back even if the app dies while ringing.
 */
private class AlarmVolume(context: Context, private val audio: AudioManager) {
    private val prefs = context.getSharedPreferences("alarm_volume", Context.MODE_PRIVATE)

    fun raise() {
        val now = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val loud = (audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) * LOUDNESS).toInt()
        if (now >= loud) return
        if (!prefs.contains(BEFORE)) prefs.edit().putInt(BEFORE, now).putInt(RAISED, loud).commit()
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, loud, 0) }
    }

    fun restore() {
        if (!prefs.contains(BEFORE)) return
        // Turned up or down by the user meanwhile: that is their new choice.
        if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == prefs.getInt(RAISED, -1)) {
            runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, prefs.getInt(BEFORE, 0), 0) }
        }
        prefs.edit().clear().commit()
    }

    private companion object {
        const val BEFORE = "before"
        const val RAISED = "raised"
        const val LOUDNESS = 0.8f
    }
}
