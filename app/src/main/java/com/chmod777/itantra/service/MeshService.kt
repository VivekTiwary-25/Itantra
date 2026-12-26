package com.chmod777.itantra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.UserManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.R
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.voice.LiveSession
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.RadioPlan
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.StatusNotice
import com.chmod777.itantra.voice.DictationSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while iTantra is on, so that messages and SOS arrive with the screen locked.
 * It decides nothing: [NetworkingRuntime] works out whether the radio should run, and this service
 * is there for as long as that says it is needed, also while Bluetooth is switched off.
 */
class MeshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false
    private var comingBack: Job? = null

    /** Nobody dictates into a phone whose screen went off, and nobody could see that it still listens. */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = DictationSession.stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ItantraNetwork.init(this)
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SWIPED && watching) {
            onSwiped()
            return START_STICKY
        }
        // Android expects this within seconds of every start, even when there is nothing left to do.
        try {
            startInForeground(NetworkingRuntime.radioStatus.value)
        } catch (e: Exception) {
            NetworkingRuntime.metrics.record("service_refused", mapOf("cause" to e.javaClass.simpleName))
            stopSelf()
            return START_NOT_STICKY
        }
        up = true
        Stopped.onServiceUp(this)
        when (intent?.action) {
            ACTION_TURN_OFF -> NetworkingRuntime.setWanted(false)
            ACTION_LEAVE_LIVE -> LiveSession.leave()
            ACTION_STOP_DICTATION -> DictationSession.stop()
            else -> NetworkingRuntime.refreshRadio(startService = false)
        }
        if (!watching) scope.launch {
            watching = true
            val talking = LiveSession.state.map { it::class }.distinctUntilChanged()
            combine(NetworkingRuntime.radioStatus, talking, DictationSession.open) { status, _, _ -> status }.collect { status ->
                if (RadioPlan.serviceNeeded(status)) startInForeground(status) else finish()
            }
        }
        if (!RadioPlan.serviceNeeded(NetworkingRuntime.radioStatus.value)) finish()
        return START_STICKY
    }

    /** Swiping the notification away stops nothing. [StatusNotice] says when it comes back. */
    private fun onSwiped() {
        comingBack?.cancel()
        val wait = StatusNotice.backAfterMs(AlertCenter.settings.keepInformed, microphoneOpen()) ?: return
        comingBack = scope.launch {
            delay(wait)
            val status = NetworkingRuntime.radioStatus.value
            if (RadioPlan.serviceNeeded(status)) startInForeground(status)
        }
    }

    /** The user swiped iTantra away from the recent apps, and the unfinished message with it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        DictationSession.clear()
        super.onTaskRemoved(rootIntent)
    }

    private fun finish() {
        up = false
        DictationSession.stop()
        Stopped.onSwitchedOff(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        up = false
        hearsInBackground = false
        unregisterReceiver(screenOff)
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground(status: RadioStatus) {
        notificationManager().createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "iTantra is on", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while iTantra can receive messages and SOS"
                setShowBadge(false)
            },
        )
        // Silent like the other one, but on top of the list and open, so that its button is in sight.
        notificationManager().createNotificationChannel(
            NotificationChannel(MICROPHONE_CHANNEL_ID, "Microphone is on", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Shown while you dictate or talk live, also when another app is in front"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        // The channel of older versions.
        notificationManager().deleteNotificationChannel("emergency_mode")
        // Before Android 11 a service like this one may always use the microphone.
        hearsInBackground = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return startForeground(NOTIFICATION_ID, notification(status))
        val ordinary = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (microphoneOpen() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android allows this only while the app is on the screen, where every session and every dictation starts, and with the
            // microphone permission. Without it the session goes on, and the microphone works on the screen only.
            val allowed = runCatching { startForeground(NOTIFICATION_ID, notification(status), ordinary or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
            hearsInBackground = allowed.isSuccess
            if (allowed.isSuccess) return
            NetworkingRuntime.metrics.record("live_microphone_refused", mapOf("cause" to allowed.exceptionOrNull()?.javaClass?.simpleName))
        }
        startForeground(NOTIFICATION_ID, notification(status), ordinary)
    }

    private fun microphoneOpen() = partner() != null || DictationSession.open.value

    /** The person this phone is calling or talking with. */
    private fun partner() = (LiveSession.state.value as? LiveState.With)?.takeIf { it !is LiveState.Invited }?.person

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun notification(status: RadioStatus): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 1, Intent(this, MeshService::class.java).setAction(ACTION_TURN_OFF), PendingIntent.FLAG_IMMUTABLE)
        val swiped = PendingIntent.getService(this, 4, Intent(this, MeshService::class.java).setAction(ACTION_SWIPED), PendingIntent.FLAG_IMMUTABLE)
        if (DictationSession.open.value) {
            val back = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 6, Intent(this, MeshService::class.java).setAction(ACTION_STOP_DICTATION), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(this, MICROPHONE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_itantra)
                .setContentTitle("iTantra is writing down what you say")
                .setContentText("The microphone is on. Nothing is sent until you are back.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(back)
                .setDeleteIntent(swiped)
                .addAction(0, "Stop", stop)
                .build()
        }
        partner()?.let { person ->
            val name = NetworkingRuntime.database.all().firstOrNull { it.nodeId.toHex() == person }?.localName ?: "someone"
            val back = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra(AlertCenter.EXTRA_OPEN, AlertCenter.OPEN_LIVE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val leave = PendingIntent.getService(this, 3, Intent(this, MeshService::class.java).setAction(ACTION_LEAVE_LIVE), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(this, MICROPHONE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_itantra)
                .setContentTitle(if (LiveSession.state.value is LiveState.Open) "Live with $name" else "Calling $name")
                .setContentText("Your microphone may be on. Tap to go back.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(back)
                .setDeleteIntent(swiped)
                .addAction(0, "Leave", leave)
                .build()
        }
        val waiting = status == RadioStatus.WAITING_FOR_BLUETOOTH
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_itantra)
            .setContentTitle(if (waiting) "iTantra needs Bluetooth" else "iTantra is on")
            .setContentText(if (waiting) "Switch Bluetooth on to receive messages and SOS." else "Receiving messages and SOS from nearby phones.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setDeleteIntent(swiped)
            .addAction(0, "Turn off", off)
            .build()
    }

    companion object {
        private const val ACTION_TURN_OFF = "com.chmod777.itantra.action.TURN_OFF"
        private const val ACTION_LEAVE_LIVE = "com.chmod777.itantra.action.LEAVE_LIVE"
        private const val ACTION_STOP_DICTATION = "com.chmod777.itantra.action.STOP_DICTATION"
        private const val ACTION_SWIPED = "com.chmod777.itantra.action.STATUS_SWIPED"
        private const val CHANNEL_ID = "itantra_on"
        private const val MICROPHONE_CHANNEL_ID = "microphone_on"
        private const val NOTIFICATION_ID = 7001

        @Volatile private var up = false

        /** The microphone that is open now stays open when another app comes to the front. */
        @Volatile var hearsInBackground = false
            private set

        /** Not again while it runs: that would bring back a notification that the user has swiped away. */
        fun start(context: Context) {
            if (!up) ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }
    }
}

/** After a restart of the phone, or an update of the app, iTantra comes back without being opened. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        // On a phone with a PIN nobody can read the app's data before the first unlock. BOOT_COMPLETED comes after that.
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        ItantraNetwork.init(context)
        NetworkingRuntime.metrics.record("came_back", mapOf("by" to intent.action?.substringAfterLast('.'), "since_boot_ms" to SystemClock.elapsedRealtime()))
        NetworkingRuntime.refreshRadio()
    }

    private companion object { val ACTIONS = setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED) }
}
