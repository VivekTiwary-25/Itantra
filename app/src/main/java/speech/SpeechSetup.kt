package speech

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.FileNotFoundException
import kotlin.concurrent.thread

/** Gets the speech files of this build ready when the app starts, in the background. */
object SpeechSetup {
    internal const val PACKED = "speech-files"
    private const val TAG = "ITANTRA_SPEECH_FILES"
    private lateinit var files: SpeechFiles
    @Volatile private var running = false

    val state: StateFlow<SpeechFiles.State> get() = files.state

    private var working = 0
    private val mutableSettled = MutableStateFlow(false)
    /** Copying is over, and so is the check after an update, which loads models of its own. Only then may others be loaded early. */
    internal val settled: StateFlow<Boolean> = mutableSettled

    @Synchronized
    private fun finished() {
        if (--working == 0) mutableSettled.value = true
    }

    /**
     * Safe to call often. Tries again after a failure, for example when the phone was full. [again]: look once more
     * although everything was there, because the big weights are now needed as files of their own.
     */
    @Synchronized
    fun start(context: Context, again: Boolean = false) {
        val app = context.applicationContext
        if (!::files.isInitialized) {
            val inApp = WeightsInApp(app)
            files = SpeechFiles(app.filesDir, { path ->
                try {
                    app.assets.open("$PACKED/$path")
                } catch (_: FileNotFoundException) {
                    null
                }
            }, { app.filesDir.usableSpace }, { delete -> synchronized(SpeechRecognizerManager.LOADING, delete) }, { !inApp.mayTry() })
        }
        if (running || (!again && files.state.value.let { it == SpeechFiles.State.Ready || it == SpeechFiles.State.NotIncluded })) return
        running = true
        working++
        mutableSettled.value = false
        thread(name = "speech files", priority = Thread.MIN_PRIORITY + 1) {
            val started = System.nanoTime()
            val result = files.install()
            running = false
            Log.i(TAG, "${result.javaClass.simpleName} after ${(System.nanoTime() - started) / 1_000_000} ms")
            // Only after an update. Until speech was heard with the new files, the old ones stay.
            if (result == SpeechFiles.State.Ready && files.hasOld()) {
                val proven = SpeechRecognizerManager(app).provesItself()
                if (proven) files.forgetOld()
                Log.i(TAG, if (proven) "old files deleted" else "old files kept")
            }
            finished()
        }
    }
}
