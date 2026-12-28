package com.chmod777.itantra.service

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.content.FileProvider
import com.chmod777.itantra.R
import com.chmod777.itantra.metrics.JsonlMetricsRecorder
import com.chmod777.itantra.metrics.JsonlMetricsRecorder.Companion.appendJson
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.TestLog
import com.chmod777.itantra.transport.BluetoothPermissions
import java.io.BufferedWriter
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One file with the last 48 hours of events, for testers without a laptop. [TestLog] decides what may be in it. */
object FullTestLog {
    /** Writes it anew and returns it. Slow with a big log: not on the main thread. */
    fun write(context: Context, nowMs: Long = System.currentTimeMillis()): File {
        NetworkingRuntime.metrics.flush()
        val folder = File(context.cacheDir, FOLDER).apply { deleteRecursively(); mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(nowMs)
        val model = Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "-")
        val file = File(folder, "iTantra-test-log-$model-$stamp.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("iTantra-test-log.jsonl"))
            val out = zip.bufferedWriter()
            facts(context, nowMs).forEach { (name, value) -> out.write(StringBuilder("{").appendJson(name).append(':').appendJson(value).append("}\n").toString()) }
            events(NetworkingRuntime.benchDirectory, nowMs, out)
            out.flush()
            zip.closeEntry()
        }
        return file
    }

    internal fun events(folder: File, nowMs: Long, out: BufferedWriter, config: PlanConfig = PlanConfig()) {
        folder.listFiles { file -> JsonlMetricsRecorder.isEventFile(file) }.orEmpty()
            .filter { it.lastModified() >= nowMs - config.testLogKeepsMs }
            .sortedBy { it.lastModified() }
            .forEach { file -> file.useLines { lines -> lines.mapNotNull { TestLog.line(it, nowMs, config) }.forEach { out.write(it); out.newLine() } } }
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val intent = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "iTantra test log").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The share sheet itself shows the file, and passes the right to read it on to the chosen app.
        intent.clipData = android.content.ClipData.newRawUri("iTantra test log", uri)
        context.startActivity(Intent.createChooser(intent, "Send test log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** What a developer would otherwise look up over the cable. */
    private fun facts(context: Context, nowMs: Long): List<Pair<String, String>> {
        val app = context.packageManager.getPackageInfo(context.packageName, 0)
        val power = context.getSystemService(PowerManager::class.java)
        val ends = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) emptyList() else runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 20)
                .filter { it.timestamp >= nowMs - PlanConfig().testLogKeepsMs }
                .map { "app_ended" to "at ${it.timestamp}, reason ${it.reason}, ${TestLog.cleaned(it.description.orEmpty())}" }
        }.getOrDefault(emptyList())
        return listOf(
            "app" to "${app.versionName}, build ${context.getString(R.string.build_commit)}, updated ${app.lastUpdateTime}",
            "phone" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.DISPLAY}",
            "bluetooth_allowed" to "${BluetoothPermissions.areGranted(context)}",
            "battery_unrestricted" to "${power.isIgnoringBatteryOptimizations(context.packageName)}",
            "power_saver" to "${power.isPowerSaveMode}",
            "experiments" to Experiments.positions(),
            "written_at" to "$nowMs",
        ) + ends
    }

    private const val FOLDER = "test-log"
}

/** A crash leaves its place in the code behind, never its message: that could quote something private. */
internal class CrashNote(private val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        runCatching {
            val root = generateSequence(error) { it.cause }.take(10).last()
            NetworkingRuntime.metrics.record("crash", mapOf("cause" to root.javaClass.name, "at" to root.stackTrace.take(6).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }))
            NetworkingRuntime.metrics.flush()
        }
        next?.uncaughtException(thread, error)
    }
}
