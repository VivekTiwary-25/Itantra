package speech

/** How much memory the speech models may take. Messages and SOS come first, so when in doubt nothing is loaded early. */
object SpeechMemory {
    /** What the phone says about itself. Below [thresholdMb] Android starts to end apps, and calls it [low]. */
    class Phone(val freeMb: Long, val thresholdMb: Long, val low: Boolean, val lowRam: Boolean)

    private const val ENGLISH_MB = 520L
    private const val INDIAN_MB = 480L
    /** Left free above Android's own limit after a model is loaded early. */
    private const val RESERVE_MB = 200L
    /** Left free after a second model is loaded. */
    private const val SECOND_RESERVE_MB = 700L

    fun needsMb(key: String) = if (ModelShelf.family(key) == "en") ENGLISH_MB else INDIAN_MB

    /** See [ModelShelf.Memory.against]. */
    fun against(key: String, freed: List<String>, second: Boolean, phone: Phone): String? {
        if (phone.lowRam) return "low ram device"
        val left = phone.freeMb + freed.sumOf { needsMb(it) } - needsMb(key)
        val reserve = phone.thresholdMb + RESERVE_MB
        return if (phone.low || left < if (second) maxOf(SECOND_RESERVE_MB, reserve) else reserve) "too little" else null
    }

    /** Only when Android itself says that memory is low, and the model does not fit either. Otherwise a sentence is always tried. */
    fun hopeless(key: String, freed: List<String>, phone: Phone) = phone.low && phone.freeMb + freed.sumOf { needsMb(it) } < needsMb(key)

    enum class LetGo { NOTHING, UNUSED, ALL }

    /** [level] is from Android's onTrimMemory. 20 only says that the app is no longer on the screen. */
    fun onTrim(level: Int): LetGo = when (level) {
        10, 15, 60, 80 -> LetGo.ALL // running low, running critical, moderate, complete
        40 -> LetGo.UNUSED // in the background, memory is not low yet
        else -> LetGo.NOTHING
    }

    /** The most memory this app has had since it was started, from the lines of /proc/self/status. */
    fun peakMb(status: List<String>): Long? =
        status.firstOrNull { it.startsWith("VmHWM:") }?.filter { it.isDigit() }?.toLongOrNull()?.div(1024)
}
