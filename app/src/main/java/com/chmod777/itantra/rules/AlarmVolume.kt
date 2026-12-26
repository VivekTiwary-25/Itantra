package com.chmod777.itantra.rules

/**
 * An alarm rings equally loud every time, whatever the alarm volume was: a first responder's alarm as loud as the
 * phone can, a priority person's a little less. The old volume is written down before it is touched, so that it can
 * be put back even if the app dies while ringing.
 */
class AlarmVolume(private val knob: Knob, private val memory: Memory, private val config: PlanConfig = PlanConfig.DEFAULT) {
    interface Knob {
        val max: Int
        var level: Int
    }

    /** Outlives the app. */
    interface Memory {
        fun load(): Raised?
        fun save(raised: Raised?)
    }

    data class Raised(val before: Int, val to: Int)

    fun raise(tone: Tone) {
        val percent = when (tone) {
            Tone.ALARM -> config.alarmVolumePercent
            Tone.PRIORITY -> config.priorityVolumePercent
            else -> return
        }
        val to = knob.max * percent / 100
        val now = knob.level
        if (now >= to) return
        memory.save(Raised(memory.load()?.before ?: now, to))
        knob.level = to
    }

    fun putBack() {
        val raised = memory.load() ?: return
        // Turned up or down by the user meanwhile: that is their new choice.
        if (knob.level == raised.to) knob.level = raised.before
        memory.save(null)
    }
}
