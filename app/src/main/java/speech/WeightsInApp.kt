package speech

import android.content.Context
import android.system.Os
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The big weights of the speech models stay inside the installed app, which holds them uncompressed. The engine is
 * told where they are: the graph gets the place of the weights in the app's file (see [ApkGraph]), and a settings file
 * names the folder of that file, because the engine otherwise refuses files outside the folder of the graph.
 *
 * Both change with every update of the app, so they are looked up each time a model is loaded.
 */
internal class WeightsInApp(private val context: Context) {
    /** Two failures, and this version unpacks the weights as version 1.3 did. */
    private val guard = HintGuard(File(context.filesDir, "$FOLDER/trying"), versionOf(context))

    class Place(val graph: String, val provider: String)

    fun mayTry() = !failed && (begun || guard.mayTry())

    fun has(folder: String): Boolean = mayTry() && try {
        context.assets.openFd("${SpeechSetup.PACKED}/$folder/${ApkGraph.WEIGHTS}").close()
        true
    } catch (_: IOException) {
        false // not in this build, or compressed
    }

    /** Null when it cannot work here. Without a [note], [begin] is to be called before the model hears for the first time. */
    fun place(folder: String, graph: File, note: Boolean = true): Place? = try {
        val (app, start) = context.assets.openFd("${SpeechSetup.PACKED}/$folder/${ApkGraph.WEIGHTS}").use {
            File(Os.readlink("/proc/self/fd/${it.parcelFileDescriptor.fd}")) to it.startOffset
        }
        if (app.name != ApkGraph.APK) throw IOException("the app's file has another name")
        val pointed = ApkGraph.pointedAt(graph.readBytes(), start) ?: throw IOException("not a graph for this")
        val out = File(context.filesDir, FOLDER).apply { mkdirs() }
        val made = File(out, "$folder-${graph.name}").apply { replaceWith(pointed) }
        val settings = File(out, "engine.txt").apply { replaceWith("SessionConfig.session.model_external_initializers_file_folder_path=${app.parent}\n".toByteArray()) }
        if (note) begin()
        Place(made.absolutePath, "cpu:${settings.absolutePath}")
    } catch (e: Exception) {
        Log.w(TAG, "weights cannot be read from the app: ${e.javaClass.simpleName}")
        failed()
        null
    }

    fun begin() = synchronized(Companion) { if (!begun) guard.begin(); begun = true }

    fun worked() = synchronized(Companion) { if (!proven) guard.worked(); proven = true }

    fun failed() = synchronized(Companion) { guard.failed(); failed = true }

    private fun File.replaceWith(bytes: ByteArray) {
        val part = File("$path.part")
        part.writeBytes(bytes)
        if (!part.renameTo(this)) throw IOException("cannot write $name")
    }

    companion object {
        private const val TAG = "ITANTRA_SPEECH_FILES"
        private const val FOLDER = "speech-in-app"

        // For the whole process: the check after an update and the user may load a model at the same time.
        @Volatile private var begun = false
        @Volatile private var failed = false
        private var proven = false

        fun versionOf(context: Context) =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString() }.getOrDefault("")
    }
}
