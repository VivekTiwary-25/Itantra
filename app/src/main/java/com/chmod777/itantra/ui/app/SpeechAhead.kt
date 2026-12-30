package com.chmod777.itantra.ui.app

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.live.LiveState
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.voice.DictationSession
import com.chmod777.itantra.voice.LiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import speech.SpeechEngine
import speech.SpeechFiles
import speech.SpeechMemory
import speech.SpeechSetup

/** Tells the speech engine when to load a model early, and when Android runs out of memory. The engine decides and does it, on its own thread. */
internal object SpeechAhead {
    @Volatile private var inFront = false
    private lateinit var choices: SharedPreferences

    /** Kept here, because Android itself holds it only weakly. */
    private var onChoice: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Once in the life of the process, before the activity has started. */
    fun start(app: Context, engine: SpeechEngine, scope: CoroutineScope) {
        choices = app.getSharedPreferences("ui_permissions", Context.MODE_PRIVATE)
        engine.loadEarly(
            languages = { if (inFront && isSetUp(app)) languages() else emptyList() },
            speaking = { CaptureSession.dictatingSinceMs != null || CaptureSession.isTranscribing || DictationSession.working > 0 || LiveSession.state.value is LiveState.Open },
            away = { !inFront },
            onLoaded = { kind, language, tookMs, cores, models, by ->
                NetworkingRuntime.metrics.record("speech_loaded", mapOf("kind" to kind, "lang" to language, "took_ms" to tookMs, "cores" to cores, "models" to models, "by" to by))
            },
            onWritten = { language, audioMs, tookMs, cores, models ->
                NetworkingRuntime.metrics.record("speech_written", mapOf("lang" to language, "audio_ms" to audioMs, "took_ms" to tookMs, "cores" to cores, "models" to models))
            },
            onMemory = { state, freeMb, early, why, peakMb ->
                NetworkingRuntime.metrics.record("speech_memory", mapOf("state" to state, "free_mb" to freeMb, "on" to early, "why" to why, "peak_mb" to peakMb))
            },
        )
        engine.setSpeed(Experiments.loadAtStart.on.value, Experiments.highPerformance.on.value)
        scope.launch { combine(Experiments.loadAtStart.on, Experiments.highPerformance.on) { early, fast -> early to fast }.collect { (early, fast) -> engine.setSpeed(early, fast) } }
        // Switched on again by hand: whatever went wrong before is tried again.
        scope.launch { Experiments.loadAtStart.on.drop(1).collect { if (it) { engine.forgetEarlyTrouble(); engine.prepare() } } }
        scope.launch { SpeechSetup.settled.collect { if (it) engine.prepare() } }

        onChoice = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == LANGUAGE || key == INTRO_SEEN) engine.prepare() }
        choices.registerOnSharedPreferenceChangeListener(onChoice)
        (app as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { if (activity is MainActivity) inFront = true }
            /** Also after a question of the setup was answered. */
            override fun onActivityResumed(activity: Activity) { if (activity is MainActivity) engine.prepare() }
            override fun onActivityStopped(activity: Activity) { if (activity is MainActivity) inFront = false }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = engine.memoryIsLow(SpeechMemory.onTrim(level))
            @Deprecated("Android still calls it")
            override fun onLowMemory() = engine.memoryIsLow(SpeechMemory.LetGo.ALL)
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
        })
    }

    /** The first setup is done, and so are the speech files and their check. */
    private fun isSetUp(app: Context) = SpeechSetup.settled.value &&
        SpeechSetup.state.value.let { it == SpeechFiles.State.Ready || it == SpeechFiles.State.NotIncluded } &&
        choices.getBoolean(INTRO_SEEN, false) && setupComplete(app)

    /** The chosen language, and then the one of the other family that was chosen last. */
    private fun languages(): List<String> {
        val chosen = choices.getString(LANGUAGE, null) ?: "en"
        if (chosen == "en") return listOf(chosen, choices.getString(LAST_INDIAN, null) ?: "hi")
        if (choices.getString(LAST_INDIAN, null) != chosen) choices.edit().putString(LAST_INDIAN, chosen).apply()
        return listOf(chosen, "en")
    }

    // The first two are written by AppState.
    private const val LANGUAGE = "message_language"
    private const val INTRO_SEEN = "onboarding_seen"
    private const val LAST_INDIAN = "last_indian_language"
}
