package speech

/**
 * The big weights of a speech model stay inside the installed app and are read from there. The small graph beside
 * them says for each matrix in which file it is, and where. This puts in the app's own file and the place of the
 * weights in it. tools/shrink_parakeet.py writes every place with twelve digits, so nothing in the graph moves.
 */
object ApkGraph {
    /** What the graph calls its weights. As long as the name of the app's file, on purpose. */
    const val WEIGHTS = "4bit.bin"
    const val APK = "base.apk"
    private const val DIGITS = 12

    // As ONNX stores two entries of a list: key and value, each with its length.
    private val location = entry("location", WEIGHTS)
    private val offset = entry("offset", "0".repeat(DIGITS)).let { it.copyOf(it.size - DIGITS) }

    private fun entry(key: String, value: String) =
        byteArrayOf(0x0A, key.length.toByte()) + key.toByteArray() + byteArrayOf(0x12, value.length.toByte()) + value.toByteArray()

    /** [start] is where the weights begin in the app's file. Null when the graph is not made for this. */
    fun pointedAt(graph: ByteArray, start: Long): ByteArray? {
        val out = graph.copyOf()
        var names = 0
        var places = 0
        var i = 0
        while (i < out.size) {
            if (out[i] == location[0]) {
                if (out.has(location, i)) {
                    APK.toByteArray().copyInto(out, i + location.size - APK.length)
                    names++
                    i += location.size
                    continue
                }
                if (out.has(offset, i) && i + offset.size + DIGITS <= out.size) {
                    val at = i + offset.size
                    val place = String(out, at, DIGITS, Charsets.US_ASCII).toLongOrNull() ?: return null
                    val digits = (start + place).toString().padStart(DIGITS, '0')
                    if (start < 0 || digits.length != DIGITS) return null
                    digits.toByteArray().copyInto(out, at)
                    places++
                    i = at + DIGITS
                    continue
                }
            }
            i++
        }
        return out.takeIf { names > 0 && names == places }
    }

    private fun ByteArray.has(part: ByteArray, at: Int): Boolean {
        if (at + part.size > size) return false
        for (k in part.indices) if (this[at + k] != part[k]) return false
        return true
    }
}
