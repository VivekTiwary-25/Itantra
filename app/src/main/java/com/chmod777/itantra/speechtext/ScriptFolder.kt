package com.chmod777.itantra.speechtext

/** Moves letters of another Indian script into the voice's script, and letters the voice never learned to the nearest one it knows. */
internal class ScriptFolder(private val w: SpokenWords, private val known: Set<Char>) {
    fun fold(text: String): String = buildString {
        for (c in text) {
            if (c in known || c.code !in 0x900..0xD7F || c in "\u0964\u0965") append(c) else append(near(c))
        }
    }

    private fun near(c: Char): String {
        val offset = (c.code - 0x900) % 0x80
        SIGNS[offset]?.let { if (c.code - offset != w.block) return near((w.block + it).toChar()).ifEmpty { "" } }
        val same = (w.block + offset).toChar()
        if (same in known) return same.toString()
        val swap = CLOSEST[offset]?.firstOrNull { (w.block + it).toChar() in known }
        if (swap != null) return (w.block + swap).toChar().toString()
        // Tamil writes one letter for the whole k-kh-g-gh row, and so on.
        ROWS.firstOrNull { offset in it }?.firstOrNull { (w.block + it).toChar() in known }?.let { return (w.block + it).toChar().toString() }
        // Marks that only colour a vowel can go; a real letter must be reported, so it is handed on unchanged.
        return if (offset in SILENT) "" else c.toString()
    }

    private companion object {
        val ROWS = listOf(0x15..0x18, 0x1A..0x1B, 0x1C..0x1D, 0x1F..0x22, 0x24..0x27, 0x2A..0x2D)

        /** Extra letters at odd places of one script -> the usual place (Malayalam chillus, Bengali khanda ta, Assamese ra and wa). */
        val SIGNS = mapOf(0x7A to 0x23, 0x7B to 0x28, 0x7C to 0x30, 0x7D to 0x32, 0x7E to 0x33, 0x7F to 0x15, 0x4E to 0x24)
        val CLOSEST = mapOf(
            0x04 to listOf(0x05), 0x0C to listOf(0x07), 0x0D to listOf(0x0F, 0x0E), 0x0E to listOf(0x0F), 0x11 to listOf(0x13, 0x12), 0x12 to listOf(0x13),
            0x01 to listOf(0x02, 0x28), 0x02 to listOf(0x01, 0x2E), 0x29 to listOf(0x28), 0x31 to listOf(0x30), 0x33 to listOf(0x32), 0x34 to listOf(0x33, 0x32),
            0x35 to listOf(0x2C, 0x2D), 0x36 to listOf(0x37, 0x38), 0x37 to listOf(0x36, 0x38), 0x44 to listOf(0x43), 0x45 to listOf(0x47, 0x46),
            0x46 to listOf(0x47), 0x49 to listOf(0x4B, 0x4A), 0x4A to listOf(0x4B), 0x43 to listOf(0x41), 0x0B to listOf(0x09), 0x57 to listOf(0x4C),
            0x60 to listOf(0x0B), 0x72 to listOf(0x0F), 0x70 to listOf(0x30), 0x71 to listOf(0x35, 0x2C),
        )
        val SILENT = setOf(0x00, 0x3C, 0x3D, 0x51, 0x52, 0x53, 0x54, 0x55, 0x56, 0x03)
    }
}
