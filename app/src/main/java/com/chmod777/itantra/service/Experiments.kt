package com.chmod777.itantra.service

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The switches on the pages "Experimental" and "Advanced". Each one is on its own, and is kept over updates. */
object Experiments {
    /** Messages are counted from here on: since a switch was last changed. So each way of sending gets its own count. */
    @Volatile var countingSinceWallMs = 0L
        private set

    private fun startCounting() {
        countingSinceWallMs = System.currentTimeMillis()
        prefs?.edit()?.putLong(COUNTING_SINCE, countingSinceWallMs)?.apply()
    }

    /** One switch. [name] is also what the test log calls it. */
    class Experiment internal constructor(val name: String, private val normally: Boolean, private val changesSending: Boolean = true) {
        private val mutableOn = MutableStateFlow(normally)
        val on: StateFlow<Boolean> = mutableOn

        internal fun load(prefs: android.content.SharedPreferences) {
            mutableOn.value = prefs.getBoolean(name, normally)
        }

        internal fun note() = NetworkingRuntime.metrics.record("experiment", mapOf("switch" to name, "on" to on.value))

        fun set(value: Boolean) {
            if (value == mutableOn.value) return
            prefs?.edit()?.putBoolean(name, value)?.apply()
            mutableOn.value = value
            if (changesSending) startCounting()
            note()
        }
    }

    /** Bluetooth's Coded PHY, beside the normal way of sending. */
    val longRange = Experiment("long_range", normally = false)

    /** The signal by which this phone is found, sent with more power. */
    val highPower = Experiment("high_power", normally = false)

    /** The English model is told the names of contacts and cities. */
    val nameHints = Experiment("name_hints", normally = true)

    /** The speech model of the chosen language is loaded when the app comes to the front, and not with the first sentence. */
    val loadAtStart = Experiment("load_at_start", normally = true, changesSending = false)

    /** Both speech models stay in memory, on more cores. Without effect when [loadAtStart] is off. */
    val highPerformance = Experiment("high_performance", normally = false, changesSending = false)

    val all: List<Experiment> = listOf(longRange, highPower, nameHints, loadAtStart, highPerformance)

    private var prefs: android.content.SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences("experiments", Context.MODE_PRIVATE).also { saved ->
            all.forEach { it.load(saved) }
            countingSinceWallMs = saved.getLong(COUNTING_SINCE, 0)
        }
        if (countingSinceWallMs == 0L) startCounting()
    }

    /** Every start of the app says once how the switches stand. */
    fun noteAll() = all.forEach { it.note() }

    private const val COUNTING_SINCE = "counting_since"

    /** For the test log: how the switches stand now. */
    fun positions(): String = all.joinToString(", ") { "${it.name} ${if (it.on.value) "on" else "off"}" }
}
