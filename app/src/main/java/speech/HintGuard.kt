package speech

import java.io.File

/**
 * Keeps name hints from ever breaking speech. The engine can end the whole app instead of reporting an
 * error, and nothing can catch that. So a note is written before hints are tried and taken away once they
 * worked. Whoever finds two of them left behind goes on without hints, until the next version.
 */
class HintGuard(private val note: File, private val version: String) {
    private fun ends(): Int = runCatching { note.readText().split(' ').takeIf { it.size == 2 && it[0] == version }?.get(1)?.toInt() }.getOrNull() ?: 0

    fun mayTry(): Boolean = ends() < TIMES

    fun begin() = write(ends() + 1)

    fun worked() = forget()

    /** The engine said so itself. No need to find out twice. */
    fun failed() = write(TIMES)

    /** The user switched hints on again. */
    fun forget() {
        runCatching { note.delete() }
    }

    private fun write(times: Int) {
        runCatching {
            note.parentFile?.mkdirs()
            note.outputStream().use {
                it.write("$version $times".toByteArray())
                it.fd.sync()
            }
        }
    }

    private companion object { const val TIMES = 2 }
}
