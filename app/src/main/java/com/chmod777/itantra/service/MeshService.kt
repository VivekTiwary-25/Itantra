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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.R
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.rules.RadioPlan
import com.chmod777.itantra.rules.RadioStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        if (intent?.action == ACTION_TURN_OFF) NetworkingRuntime.setWanted(false) else NetworkingRuntime.refreshRadio(startService = false)
        if (!watching) scope.launch {
            watching = true
            NetworkingRuntime.radioStatus.collect { status ->
                if (RadioPlan.serviceNeeded(status)) notificationManager().notify(NOTIFICATION_ID, notification(status)) else finish()
            }
        }
        if (!RadioPlan.serviceNeeded(NetworkingRuntime.radioStatus.value)) finish()
        return START_STICKY
    }

    private fun finish() {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification(status), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification(status))
        }
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    private fun notification(status: RadioStatus): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val off = PendingIntent.getService(this, 1, Intent(this, MeshService::class.java).setAction(ACTION_TURN_OFF), PendingIntent.FLAG_IMMUTABLE)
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
        private const val CHANNEL_ID = "itantra_on"
        private const val NOTIFICATION_ID = 7001

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
    }
}

/** After a restart of the phone, or an update of the app, iTantra comes back without being opened. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        ItantraNetwork.init(context)
        NetworkingRuntime.refreshRadio()
    }
}
