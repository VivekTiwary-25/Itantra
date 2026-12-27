package com.chmod777.itantra.debug

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** DEBUG BUILDS ONLY. When the main thread stands still, this writes down where. */
object MainWatch {
    private const val TAG = "ITANTRA_STALL"
    @Volatile private var on = false

    fun start() {
        if (on) return
        on = true
        val main = Handler(Looper.getMainLooper())
        Thread({
            while (true) {
                val asked = SystemClock.uptimeMillis()
                val answered = AtomicBoolean()
                main.post { answered.set(true) }
                var told = 0
                while (!answered.get()) {
                    Thread.sleep(100)
                    val late = SystemClock.uptimeMillis() - asked
                    if (late > 1_500L * (told + 1) && told < 8) {
                        told++
                        val all = Thread.getAllStackTraces()
                        Log.w(TAG, "main late $late ms at " + Looper.getMainLooper().thread.stackTrace.take(25).joinToString(" < "))
                        if (told == 2) all.filterKeys { it.name.startsWith("voice") || it.name.startsWith("Default") || it.name == "itantra-mic" }
                            .forEach { (thread, stack) -> Log.w(TAG, "${thread.name} ${thread.state} at " + stack.take(12).joinToString(" < ")) }
                    }
                }
                val took = SystemClock.uptimeMillis() - asked
                if (took > 1_500) Log.w(TAG, "main was away for $took ms")
                Thread.sleep(300)
            }
        }, "main-watch").apply { isDaemon = true }.start()
    }
}
