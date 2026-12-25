package com.chmod777.itantra.rules

/** What the user is told about Bluetooth. */
enum class RadioStatus { OFF_BY_USER, NEEDS_PERMISSION, WAITING_FOR_BLUETOOTH, ON }

enum class RadioAction { NONE, START, STOP }

/**
 * Whether the radio should be running, worked out afresh every time something changes. Because it
 * never depends on the order things happened in, starting with Bluetooth off, switching it off and
 * on, and a restart of the phone all end in the right place.
 */
object RadioPlan {
    fun status(wanted: Boolean, permitted: Boolean, bluetoothOn: Boolean): RadioStatus = when {
        !wanted -> RadioStatus.OFF_BY_USER
        !permitted -> RadioStatus.NEEDS_PERMISSION
        !bluetoothOn -> RadioStatus.WAITING_FOR_BLUETOOTH
        else -> RadioStatus.ON
    }

    fun action(status: RadioStatus, running: Boolean): RadioAction = when {
        status == RadioStatus.ON && !running -> RadioAction.START
        status != RadioStatus.ON && running -> RadioAction.STOP
        else -> RadioAction.NONE
    }

    /** The service stays up while it waits for Bluetooth, or nothing would notice it coming back. */
    fun serviceNeeded(status: RadioStatus): Boolean = status == RadioStatus.ON || status == RadioStatus.WAITING_FOR_BLUETOOTH
}
