package com.chmod777.itantra.service

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.VolumeShaper
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.chmod777.itantra.R
import com.chmod777.itantra.rules.AlarmVolume
import com.chmod777.itantra.rules.Buzz
import com.chmod777.itantra.rules.Tone

/** Plays one tone at a time: iTantra's own alarm for an SOS, and the phone's own sounds for the rest. Speech is played elsewhere. */
class SoundPlayer(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val alarmVolume = AlarmVolume(AlarmKnob(audio), AlarmMemory(app))
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)
    private var player: MediaPlayer? = null

    init {
        // If the app died in the middle of an alarm, the user's own volume comes back now.
        alarmVolume.putBack()
    }

    /** [onDone] runs only when the tone ended by itself, on the main thread. */
    fun start(tone: Tone, onDone: () -> Unit) = start(tone, onDone, MAX_AGAIN)

    private fun start(tone: Tone, onDone: () -> Unit, again: Int) {
        stop()
        val alarm = tone == Tone.ALARM || tone == Tone.PRIORITY
        val (type, usage) = when (tone) {
            Tone.ALARM, Tone.PRIORITY -> RingtoneManager.TYPE_ALARM to AudioAttributes.USAGE_ALARM
            Tone.RING -> RingtoneManager.TYPE_RINGTONE to AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            Tone.CHIME, Tone.SPEECH -> RingtoneManager.TYPE_NOTIFICATION to AudioAttributes.USAGE_NOTIFICATION
        }
        if (alarm) {
            alarmVolume.raise(tone)
            vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0), AudioAttributes.USAGE_ALARM)
        }
        val attributes = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        // A phone without an alarm sound of its own still has another one.
        val own = if (tone == Tone.ALARM) listOf(Uri.parse("android.resource://${app.packageName}/${R.raw.sos_alarm}")) else emptyList()
        val sources = own + listOf(type, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION).distinct()
            .mapNotNull { RingtoneManager.getActualDefaultRingtoneUri(app, it) ?: RingtoneManager.getDefaultUri(it) }
        for (source in sources) {
            val next = MediaPlayer()
            try {
                next.setAudioAttributes(attributes)
                next.setDataSource(app, source)
                next.isLooping = tone != Tone.CHIME
                next.setOnCompletionListener { onDone() }
                next.setOnErrorListener { _, what, _ ->
                    NetworkingRuntime.metrics.record("tone_broke", mapOf("tone" to tone.name, "what" to what, "again" to again))
                    // Headphones that come or go must not end an alarm that nobody has answered.
                    if (next === player && again > 0 && tone != Tone.CHIME) start(tone, onDone, again - 1) else if (next === player) onDone()
                    true
                }
                next.prepare()
                if (hushed) next.setVolume(0f, 0f)
                // Never a sudden full blast, least of all into someone's earphones.
                if (alarm) next.createVolumeShaper(GENTLE).apply(VolumeShaper.Operation.PLAY)
                next.start()
                player = next
                noteRoute(next, tone)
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
        alarmVolume.putBack()
    }

    /** Only the kind of output, never its name: 2 is the loudspeaker, 3 and 4 wired, 7 and 8 Bluetooth. */
    private fun noteRoute(playing: MediaPlayer, tone: Tone) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        playing.addOnRoutingChangedListener({ NetworkingRuntime.metrics.record("sound_route", mapOf("tone" to tone.name, "output" to it.routedDevice?.type)) }, Handler(Looper.getMainLooper()))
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

        private const val MAX_AGAIN = 3
        private val GENTLE = VolumeShaper.Configuration.Builder().setDuration(10_000).setCurve(floatArrayOf(0f, 1f), floatArrayOf(0.3f, 1f)).setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR).build()

        /** "Total silence": not even an alarm may sound, and only the user can change that. */
        fun totalSilence(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java).currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE
    }
}

private class AlarmKnob(private val audio: AudioManager) : AlarmVolume.Knob {
    override val max get() = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    override var level: Int
        get() = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        set(value) { runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, value, 0) } }
}

private class AlarmMemory(context: Context) : AlarmVolume.Memory {
    private val prefs = context.getSharedPreferences("alarm_volume", Context.MODE_PRIVATE)
    override fun load() = if (prefs.contains(BEFORE)) AlarmVolume.Raised(prefs.getInt(BEFORE, 0), prefs.getInt(RAISED, -1)) else null
    override fun save(raised: AlarmVolume.Raised?) {
        // On disk before the volume changes, or a crash in between would leave it loud.
        if (raised == null) prefs.edit().clear().commit()
        else prefs.edit().putInt(BEFORE, raised.before).putInt(RAISED, raised.to).commit()
    }

    private companion object {
        const val BEFORE = "before"
        const val RAISED = "raised"
    }
}
