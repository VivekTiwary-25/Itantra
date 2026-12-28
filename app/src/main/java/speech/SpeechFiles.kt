package speech

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Unpacks the speech files that come inside the app into its private folder [target], once. The speech engine
 * can only read the big ones from a real path. Plain Kotlin, no Android.
 *
 * [open] reads one packed file, or returns null when this build does not contain it. Every file is
 * checked against the list, so a copy that was cut short by a crash or a full phone is noticed and
 * done again, and nothing that is already right is copied twice. What a newer version no longer needs is
 * deleted by [forgetOld]. A model that is replaced gets a new folder, so that old and new parts are never
 * mixed while an update is copying.
 */
class SpeechFiles(
    private val target: File,
    private val open: (path: String) -> InputStream?,
    private val freeBytes: () -> Long,
    /** Runs the deleting while no model is being loaded: the engine ends the app when a file goes missing under it. */
    private val whileNoneLoads: (() -> Unit) -> Unit = { it() },
    /** True where the engine cannot read the big weights inside the app, so that they are unpacked too. */
    private val unpackAll: () -> Boolean = { false },
) {
    sealed interface State {
        data object Waiting : State
        /** [done] and [total] in bytes. */
        data class Copying(val done: Long, val total: Long) : State { val percent get() = if (total == 0L) 100 else (done * 100 / total).toInt() }
        data object Ready : State
        /** This build came without these files, as on a developer's laptop. What is on the phone already still works. */
        data object NotIncluded : State
        data class NoSpace(val needBytes: Long) : State
        data object Failed : State
    }

    class Entry(val path: String, val size: Long, val sha256: String)

    private val mutableState = MutableStateFlow<State>(State.Waiting)
    val state: StateFlow<State> = mutableState

    /** Blocks for as long as the copying takes. Safe to call again after a failure. */
    @Synchronized
    fun install(): State {
        mutableState.value = try {
            run()
        } catch (_: IOException) {
            State.Failed
        }
        return mutableState.value
    }

    private fun run(): State {
        val entries = wanted() ?: return State.NotIncluded
        target.mkdirs()
        val known = known().toMutableSet()
        val total = entries.sumOf { it.size }
        var done = 0L
        val missing = entries.filter { e ->
            val right = isRight(e, known)
            if (right) done += e.size
            !right
        }
        // A copy is written beside the old file, so both are there for a moment.
        val need = missing.sumOf { it.size }
        if (need > 0 && freeBytes() < need + SPARE_BYTES) return State.NoSpace(need + SPARE_BYTES)
        for (e in missing) {
            copy(e) { mutableState.value = State.Copying(done + it, total) }
            done += e.size
            known += line(e)
            record.writeText(known.joinToString("\n"))
        }
        return State.Ready
    }

    private val record = File(target, RECORD)
    private fun known(): Set<String> = if (record.isFile) record.readLines().toSet() else emptySet()

    /** What has to be on the phone. Null when this build has no speech files. */
    private fun wanted(): List<Entry>? {
        val files = open(LIST)?.use { parse(String(it.readBytes())) } ?: return null
        return if (unpackAll()) files + (open(IN_APP)?.use { parse(String(it.readBytes())) } ?: emptyList()) else files
    }

    /** True when files of an older version are still there. */
    @Synchronized
    fun hasOld(): Boolean = wanted()?.let { (known() - it.map(::line).toSet()).isNotEmpty() } == true

    /**
     * Deletes what an older version of the app unpacked and this one no longer needs. Only what is in our own record.
     * To be called when speech was heard with the new files.
     */
    @Synchronized
    fun forgetOld() {
        if (state.value != State.Ready) return
        val entries = wanted() ?: return
        val current = entries.map(::line)
        val needed = entries.map { it.path }.toSet()
        whileNoneLoads {
            for (e in (known() - current.toSet()).mapNotNull { runCatching { parse(it).single() }.getOrNull() }) {
                if (e.path in needed) continue
                var file = File(target, e.path)
                file.delete()
                // A folder is only deleted when nothing is left in it.
                while (true) { file = file.parentFile ?: break; if (file == target || !file.delete()) break }
            }
        }
        record.writeText(current.joinToString("\n"))
    }

    private fun isRight(e: Entry, known: MutableSet<String>): Boolean {
        val file = File(target, e.path)
        if (!file.isFile || file.length() != e.size) return false
        if (line(e) in known) return true
        // Put there by an older way of installing. Reading it is quicker than copying it again.
        if (file.inputStream().use { digest(it) { _, _, _ -> } } != e.sha256) return false
        known += line(e)
        File(target, RECORD).writeText(known.joinToString("\n"))
        return true
    }

    private fun copy(e: Entry, progress: (Long) -> Unit) {
        val file = File(target, e.path)
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        val source = open(e.path) ?: throw IOException("not in the app: ${e.path}")
        val sum = source.use { input -> part.outputStream().use { out -> digest(input) { bytes, count, sofar -> out.write(bytes, 0, count); progress(sofar) } } }
        if (part.length() != e.size || sum != e.sha256) {
            part.delete()
            throw IOException("damaged: ${e.path}")
        }
        if (!part.renameTo(file)) {
            file.delete()
            if (!part.renameTo(file)) throw IOException("cannot put ${e.path} in place")
        }
    }

    private inline fun digest(input: InputStream, each: (ByteArray, Int, Long) -> Unit): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        var sofar = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            sha.update(buffer, 0, n)
            sofar += n
            each(buffer, n, sofar)
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** In the app: one line per file, "size sha256 path". */
        const val LIST = "files.txt"
        /** The same for the big weights, which are read inside the app and not unpacked. */
        const val IN_APP = "in-app.txt"
        const val RECORD = "speech-files.installed"
        /** Left free for the phone itself. */
        const val SPARE_BYTES = 200L * 1024 * 1024

        private fun line(e: Entry) = "${e.size} ${e.sha256} ${e.path}"

        fun parse(list: String): List<Entry> = list.lines().filter { it.isNotBlank() }.map { line ->
            val (size, sha, path) = line.trim().split(' ', limit = 3).also { if (it.size != 3) throw IOException("bad line") }
            if (path.startsWith("/") || path.split('/').any { it == ".." }) throw IOException("bad path")
            Entry(path, size.toLongOrNull() ?: throw IOException("bad size"), sha)
        }
    }
}
