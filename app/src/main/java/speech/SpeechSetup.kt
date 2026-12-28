package speech

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.StateFlow
import java.io.FileNotFoundException
import kotlin.concurrent.thread

/** Unpacks the speech files of this build when the app starts, in the background. */
object SpeechSetup {
    private const val PACKED = "speech-files"
    private lateinit var files: SpeechFiles
    @Volatile private var running = false

    val state: StateFlow<SpeechFiles.State> get() = files.state

    /** Safe to call often. Tries again after a failure, for example when the phone was full. */
    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        if (!::files.isInitialized) {
            files = SpeechFiles(app.filesDir, { path ->
                try {
                    app.assets.open("$PACKED/$path")
                } catch (_: FileNotFoundException) {
                    null
                }
            }, { app.filesDir.usableSpace }, { delete -> synchronized(SpeechRecognizerManager.LOADING, delete) })
        }
        if (running || files.state.value.let { it == SpeechFiles.State.Ready || it == SpeechFiles.State.NotIncluded }) return
        running = true
        thread(name = "speech files", priority = Thread.MIN_PRIORITY + 1) {
            val started = System.nanoTime()
            val result = files.install()
            running = false
            Log.i("ITANTRA_SPEECH_FILES", "${result.javaClass.simpleName} after ${(System.nanoTime() - started) / 1_000_000} ms")
        }
    }
}
