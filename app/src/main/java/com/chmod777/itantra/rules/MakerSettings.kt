package com.chmod777.itantra.rules

/**
 * What the makers that stop apps by themselves want to have changed. No app can read or change
 * these switches, and most makers let no other app open the page with them. Then the card opens the
 * nearest page that Android does open, and says the rest step by step.
 */
object MakerSettings {
    /** The pages every app may open. */
    enum class Start { APP_INFO, BATTERY, SETTINGS }

    data class Guide(val title: String, val start: Start, val steps: List<String>)

    fun guides(maker: String): List<Guide> = when (maker.lowercase()) {
        // Seen on a realme RMX3392, Android 14, realme UI 5.
        "realme", "oppo", "oneplus" -> listOf(
            Guide(RUNNING, Start.APP_INFO, listOf("Tap OPEN, then Battery usage.", "Switch on Allow foreground activity.", "Switch on Allow background activity.", "If you see Allow auto launch, switch it on.")),
        )
        // Seen on a vivo V2059, Android 13, Funtouch OS 13. Its battery manager really stopped iTantra there.
        "vivo", "iqoo" -> listOf(
            Guide(RUNNING, Start.BATTERY, listOf("Tap OPEN, then Background power consumption management.", "Find iTantra in the list and tap it.", "Choose Don't restrict background power usage.")),
            Guide(STARTING, Start.SETTINGS, listOf("Tap OPEN, then Apps.", "Tap Special app access, then Autostart.", "Tap iTantra and switch on Allow autostart.")),
        )
        "xiaomi", "redmi", "poco" -> listOf(
            Guide(RUNNING, Start.APP_INFO, listOf("Tap OPEN and switch Autostart on.", "Tap Battery saver and choose No restrictions.", "Open the recent apps and lock iTantra there.")),
        )
        "samsung" -> listOf(Guide(RUNNING, Start.APP_INFO, listOf("Tap OPEN, then Battery.", "Choose Unrestricted.")))
        "huawei", "honor" -> listOf(
            Guide(RUNNING, Start.APP_INFO, listOf("Tap OPEN, then Battery, then App launch.", "Switch Manage automatically off.", "Allow all three switches.")),
        )
        else -> emptyList()
    }

    /** A page may only be offered when Android will really open it for this app. */
    fun canOpen(exported: Boolean, permission: String?, granted: (String) -> Boolean) = exported && (permission == null || granted(permission))

    private const val RUNNING = "Keep running in the background"
    private const val STARTING = "Start by itself"
}
