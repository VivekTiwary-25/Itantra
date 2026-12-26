package com.chmod777.itantra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ItantraNetwork.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android expects this within seconds of every start, even when there is nothing left to do.
        try {
            startInForeground(NetworkingRuntime.radioStatus.value)
        } catch (e: Exception) {
            NetworkingRuntime.metrics.record("service_refused", mapOf("cause" to e.javaClass.simpleName))
            stopSelf()
            return START_NOT_STICKY
        }
        Stopped.onServiceUp(this)
        when (intent?.action) {
            ACTION_TURN_OFF -> NetworkingRuntime.setWanted(false)
            ACTION_LEAVE_LIVE -> LiveSession.leave()
            else -> NetworkingRuntime.refreshRadio(startService = false)
        }
        if (!watching) scope.launch {
            watching = true
            val talking = LiveSession.state.map { it::class }.distinctUntilChanged()
            combine(NetworkingRuntime.radioStatus, talking) { status, _ -> status }.collect { status ->
                if (RadioPlan.serviceNeeded(status)) startInForeground(status) else finish()
            }
        }
        if (!RadioPlan.serviceNeeded(NetworkingRuntime.radioStatus.value)) finish()
        return START_STICKY
    }

    private fun finish() {
        Stopped.onSwitchedOff(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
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
        // The channel of older versions.
        notificationManager().deleteNotificationChannel("emergency_mode")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return startForeground(NOTIFICATION_ID, notification(status))
        val ordinary = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (partner() != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android allows this only while the app is on the screen, where every session starts, and with the
            // microphone permission. Without it the session goes on, and the microphone works on the screen only.
            val allowed = runCatching { startForeground(NOTIFICATION_ID, notification(status), ordinary or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
            if (allowed.isSuccess) return
            NetworkingRuntime.metrics.record("live_microphone_refused", mapOf("cause" to allowed.exceptionOrNull()?.javaClass?.simpleName))
        }
        startForeground(NOTIFICATION_ID, notification(status), ordinary)
    }

    /** The person this phone is calling or talking with. */
    private fun partner() = (LiveSession.state.value as? LiveState.With)?.takeIf { it !is LiveState.Invited }?.person

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun notification(status: RadioStatus): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 1, Intent(this, MeshService::class.java).setAction(ACTION_TURN_OFF), PendingIntent.FLAG_IMMUTABLE)
        partner()?.let { person ->
            val name = NetworkingRuntime.database.all().firstOrNull { it.nodeId.toHex() == person }?.localName ?: "someone"
            val back = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra(AlertCenter.EXTRA_OPEN, AlertCenter.OPEN_LIVE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val leave = PendingIntent.getService(this, 3, Intent(this, MeshService::class.java).setAction(ACTION_LEAVE_LIVE), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_itantra)
                .setContentTitle(if (LiveSession.state.value is LiveState.Open) "Live with $name" else "Calling $name")
                .setContentText("Your microphone may be on. Tap to go back.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(back)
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
            .addAction(0, "Turn off", off)
            .build()
    }

    companion object {
        private const val ACTION_TURN_OFF = "com.chmod777.itantra.action.TURN_OFF"
        private const val ACTION_LEAVE_LIVE = "com.chmod777.itantra.action.LEAVE_LIVE"
        private const val CHANNEL_ID = "itantra_on"
        private const val NOTIFICATION_ID = 7001

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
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
