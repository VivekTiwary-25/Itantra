package com.chmod777.itantra.ui.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.service.SoundPlayer
import com.chmod777.itantra.transport.BluetoothPermissions

/** Whether everything the app cannot work without has been allowed. */
internal fun setupComplete(context: Context) = BluetoothPermissions.areGranted(context) && notificationsAllowed(context) && runsWithScreenOff(context)

/** Since Android 14 the user can take it away. */
internal fun canCoverTheScreen(context: Context) =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

/** What the makers that stop apps by themselves want to have changed. The app cannot read or do any of it. */
private fun makerSteps(): String? = when (Build.MANUFACTURER.lowercase()) {
    "realme", "oppo", "oneplus" -> "Battery, App battery management, iTantra: allow auto-launch, foreground and background activity. In the app's settings allow pop-ups while it runs in the background."
    "vivo", "iqoo" -> "Switch Autostart on. Under Battery allow background power use. Open the recent apps and lock iTantra there."
    "xiaomi", "redmi", "poco" -> "Switch Background autostart on. Set the app's battery saver to No restrictions. Open the recent apps and lock iTantra there."
    "samsung" -> "Set the app's battery use to Unrestricted, and keep iTantra out of the sleeping apps."
    else -> null
}

private fun notificationsAllowed(context: Context) = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
private fun runsWithScreenOff(context: Context) = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
private fun has(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

/**
 * One place for everything Android has to be asked, with the reason in plain words. It shows what
 * is true now, also when something was changed in Android's own settings.
 */
@Composable
internal fun SetupScreen(onDone: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    val asker = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        checks++
        ItantraNetwork.refresh()
        // Android shows no question at all after two refusals. Its settings page always works.
        if (answers.isNotEmpty() && answers.values.none { it }) openAppSettings(context)
    }
    val lifecycle = (context.findActivity() as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) checks++ }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "Setup", onBack = onDone)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            // Reading [checks] here is what makes the list look again.
            val permissions = remember(checks) { BluetoothPermissions.areGranted(context) }
            Item("Nearby phones", "Bluetooth carries your messages. iTantra never looks at your location.", permissions) {
                asker.launch(BluetoothPermissions.requiredRuntimePermissions())
            }
            Item("Notifications", "So you see a message or an SOS when the app is closed.", remember(checks) { notificationsAllowed(context) }) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !has(context, Manifest.permission.POST_NOTIFICATIONS)) {
                    asker.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                } else {
                    openAppSettings(context)
                }
            }
            Item("Work with the screen off", "Without this Android stops iTantra after a while, and nothing reaches you.", remember(checks) { runsWithScreenOff(context) }) {
                askToRunWithScreenOff(context)
            }
            Item("Microphone", "To turn your voice into text. Nothing is recorded unless you ask.", remember(checks) { has(context, Manifest.permission.RECORD_AUDIO) }) {
                asker.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Item("Ring over a locked screen", "For people you let ring like an alarm.", remember(checks) { canCoverTheScreen(context) }) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { openAppSettings(context) }
                }
            }
            val autostart = remember { autostartPage(context) }
            if (autostart != null) {
                Item("Start by itself", "This phone's maker has a list of apps that may start by themselves. Switch iTantra on in it.", done = null) {
                    runCatching { context.startActivity(autostart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { openAppSettings(context) }
                }
            }
            if (remember(checks) { SoundPlayer.totalSilence(context) }) {
                WarningStrip("This phone is in total silence. Android blocks even alarms now, so an SOS alarm cannot ring.", Modifier.padding(vertical = 8.dp))
            }
            makerSteps()?.let { steps ->
                Text("On this phone also", color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                Text(steps, color = Ink.muted, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            }
            TestRingRow()
        }
        PrimaryPill("Done", onClick = onDone, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
    }
}

/** [done] is null for a setting that Android lets nobody read. */
@Composable
private fun Item(title: String, why: String, done: Boolean?, onAllow: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Ink.surface)
            .clickable(enabled = done != true, onClick = onAllow)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(why, color = Ink.muted, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Spacer(Modifier.width(14.dp))
        Text(
            when (done) { true -> "Done"; false -> "ALLOW"; null -> "OPEN" },
            color = if (done == true) Ink.quiet else Ink.gold,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

internal fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@SuppressLint("BatteryLife") // Receiving an SOS with the screen off is what the app is for.
private fun askToRunWithScreenOff(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
    runCatching { context.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .recoverCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { openAppSettings(context) }
}

/** The makers that stop apps on their own keep the switch on a page of their own. */
private fun autostartPage(context: Context): Intent? = listOf(
    "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.view.StartupAppListActivity",
    "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
    "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
    "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
    "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
    "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
).map { (pkg, page) -> Intent().setComponent(ComponentName(pkg, page)) }
    .firstOrNull { context.packageManager.resolveActivity(it, 0) != null }
    ?: if (Build.MANUFACTURER.lowercase() in setOf("realme", "oppo", "oneplus", "xiaomi", "vivo", "iqoo")) Intent(Settings.ACTION_SETTINGS) else null
