package com.chmod777.itantra.rules

/** What this phone still does with other people's messages. Its own, and every SOS, are never affected. */
enum class Carry {
    YES,
    /** Keeps and hands over what it has, and takes nothing more. */
    NOTHING_NEW,
    /** Lets go of what it was carrying. */
    NOTHING,
}

/** When battery or space runs low, other people's messages are the first thing to give up. */
class CarryRules(private val config: PlanConfig) {
    private var batteryLow = false

    /** [batteryPercent] is null when the phone does not say. */
    fun decide(batteryPercent: Int?, charging: Boolean, freeBytes: Long): Carry {
        batteryLow = !charging && batteryPercent != null &&
            batteryPercent <= config.carryBatteryLow.let { if (batteryLow) config.carryBatteryFine - 1 else it }
        return when {
            freeBytes < config.carryDropBelowBytes -> Carry.NOTHING
            batteryLow || freeBytes < config.carryStopBelowBytes -> Carry.NOTHING_NEW
            else -> Carry.YES
        }
    }
}
