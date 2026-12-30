package com.chmod777.itantra.rules

/**
 * The log that a tester sends when no laptop is near. It is made from the app's own event files, and
 * only what is listed here can get into it: a field nobody has thought about stays out.
 */
object TestLog {
    /** Numbers, and words that the app itself chose. Never a text, a name, an id or a key. */
    private val FIELDS = (
        "t_ns wall_ms ev sdk key_protection " +
            "link type bytes mtu write_ns fragments fragment_bytes frame_bytes frames role since_open_ns status peer rssi attempt transport " +
            "summaries wants tombstones_tx pages mode ack applied tokens handshake_ns apart_ms older newer kept dropped code ok success " +
            "hops hops_traversed payload_bytes send_ns rtt_ns proc_ns relay_proc_ns send_done_ns in_link out_link " +
            "alert tone output kind why cause reason how state signal frame taken scanned by since_boot_ms for_ms ms " +
            "lang source chars audio_ms took_ms at " +
            "switch on " +
            "tx rx dbm phy heard_ago_ms sent arrived waiting " +
            "through_phones times cores models free_mb peak_mb"
        ).split(' ').toSet()

    /** `"name":value`, as [com.chmod777.itantra.metrics.JsonlMetricsRecorder] writes it. */
    private val FIELD = Regex("\"([a-z_]+)\":(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\"]+)")
    /** Bluetooth addresses, long hexadecimal ids and keys, base64, e-mail addresses and long numbers. */
    private val PRIVATE = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}|\\b[0-9A-Fa-f]{12,}\\b|[A-Za-z0-9+/_=-]{32,}|[\\w.+-]+@[\\w.-]+|\\+?\\d[\\d -]{8,}\\d")
    private const val LONGEST_WORDS = 160

    /** One line of an event file, or null when it is too old, or no event at all. */
    fun line(raw: String, nowMs: Long, config: PlanConfig = PlanConfig()): String? {
        if (!raw.startsWith('{') || !raw.endsWith('}')) return null
        val fields = FIELD.findAll(raw).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val at = fields.firstOrNull { it.first == "wall_ms" }?.second?.toLongOrNull() ?: return null
        if (at < nowMs - config.testLogKeepsMs || fields.none { it.first == "ev" }) return null
        return fields.filter { it.first in FIELDS }.joinToString(",", "{", "}") { (name, value) ->
            "\"$name\":" + if (value.startsWith('"')) '"' + cleaned(value.substring(1, value.length - 1)) + '"' else value
        }
    }

    /** Words from Android or a library, for example why a connection failed. */
    fun cleaned(words: String): String = words.replace(PRIVATE, "…").take(LONGEST_WORDS).trimEnd('\\')
}
