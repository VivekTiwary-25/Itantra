package speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class SpeechFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val packed = HashMap<String, ByteArray>()
    private val opened = ArrayList<String>()
    private var free = Long.MAX_VALUE
    private var breakAfter = Int.MAX_VALUE

    private fun pack(vararg files: Pair<String, ByteArray>) {
        packed.clear()
        packed += files
        packed[SpeechFiles.LIST] = files.joinToString("\n") { (path, bytes) ->
            "${bytes.size} ${MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }} $path"
        }.toByteArray()
    }

    private var unpackAll = false
    private fun files() = SpeechFiles(File(folder.root, "speech"), { path ->
        opened += path
        packed[path]?.let { bytes ->
            object : InputStream() {
                private val inner = ByteArrayInputStream(bytes)
                override fun read() = inner.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (path != SpeechFiles.LIST && breakAfter-- <= 0) throw IOException("cut off")
                    return inner.read(b, off, minOf(len, 1_000))
                }
            }
        }
    }, { free }, unpackAll = { unpackAll })

    /** What stays inside the app and is read from there. */
    private fun inApp(path: String, bytes: ByteArray) {
        packed[path] = bytes
        packed[SpeechFiles.IN_APP] = "${bytes.size} ${MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }} $path".toByteArray()
    }

    private fun onPhone(path: String) = File(folder.root, "speech/$path")
    private val big = ByteArray(50_000) { (it * 7).toByte() }
    private val small = "tokens".toByteArray()

    @Test
    fun `everything arrives, and the next start copies nothing`() {
        pack("shared/weights.bin" to big, "hi/tokens.txt" to small)
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertArrayEquals(big, onPhone("shared/weights.bin").readBytes())
        assertArrayEquals(small, onPhone("hi/tokens.txt").readBytes())
        opened.clear()
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertEquals(listOf(SpeechFiles.LIST), opened)
    }

    @Test
    fun `a copy that was cut off is done again, and what was finished stays`() {
        pack("a.bin" to small, "b.bin" to big)
        breakAfter = 20
        assertEquals(SpeechFiles.State.Failed, files().install())
        assertFalse("half a file never carries the real name", onPhone("b.bin").exists())
        breakAfter = Int.MAX_VALUE
        opened.clear()
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertEquals(listOf(SpeechFiles.LIST, "b.bin"), opened)
        assertArrayEquals(big, onPhone("b.bin").readBytes())
        assertEquals(emptyList<String>(), folder.root.walk().filter { it.name.endsWith(".part") }.map { it.name }.toList())
    }

    @Test
    fun `an update brings only the files that changed`() {
        pack("a.bin" to small, "b.bin" to big)
        files().install()
        val changed = big.copyOf().also { it[100] = 99 }
        pack("a.bin" to small, "b.bin" to changed)
        opened.clear()
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertEquals(listOf(SpeechFiles.LIST, "b.bin"), opened)
        assertArrayEquals(changed, onPhone("b.bin").readBytes())
    }

    @Test
    fun `files that were pushed by a laptop before are kept if they are right`() {
        pack("a.bin" to small, "b.bin" to big)
        onPhone("a.bin").apply { parentFile!!.mkdirs(); writeBytes(small) }
        onPhone("b.bin").writeBytes(big.copyOf().also { it[5] = 1 })
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertEquals(listOf(SpeechFiles.LIST, "b.bin"), opened)
        assertArrayEquals(big, onPhone("b.bin").readBytes())
    }

    @Test
    fun `a full phone is told before anything is copied`() {
        pack("b.bin" to big)
        free = 1_000_000
        val state = files().install()
        assertEquals(SpeechFiles.State.NoSpace(big.size + SpeechFiles.SPARE_BYTES), state)
        assertEquals(listOf(SpeechFiles.LIST), opened)
    }

    @Test
    fun `a damaged file is never used`() {
        pack("b.bin" to big)
        packed["b.bin"] = big.copyOf().also { it[7] = 1 }
        assertEquals(SpeechFiles.State.Failed, files().install())
        assertFalse(onPhone("b.bin").exists())
    }

    @Test
    fun `a build without the files leaves the phone as it is`() {
        onPhone("b.bin").apply { parentFile!!.mkdirs(); writeBytes(big) }
        assertEquals(SpeechFiles.State.NotIncluded, files().install())
        assertTrue(onPhone("b.bin").exists())
    }

    @Test
    fun `a list that points outside the folder is refused`() {
        pack("../x.bin" to small)
        assertEquals(SpeechFiles.State.Failed, files().install())
        assertFalse(File(folder.root, "x.bin").exists())
    }

    @Test
    fun `what a newer version no longer needs is deleted, but not before somebody says so`() {
        pack("old/model.bin" to big, "same.txt" to small)
        files().install()
        pack("new/model.bin" to big.copyOf().also { it[3] = 9 }, "same.txt" to small)
        breakAfter = 20
        val files = files()
        assertEquals(SpeechFiles.State.Failed, files.install())
        assertTrue("the old model still works meanwhile", onPhone("old/model.bin").exists())
        breakAfter = Int.MAX_VALUE
        assertEquals(SpeechFiles.State.Ready, files.install())
        assertTrue(files.hasOld())
        assertTrue("the new one has not been heard yet", onPhone("old/model.bin").exists())
        files.forgetOld()
        assertFalse(onPhone("old/model.bin").exists())
        assertFalse("nor its empty folder", onPhone("old").exists())
        assertTrue(onPhone("same.txt").exists())
        assertTrue(onPhone("new/model.bin").exists())
        opened.clear()
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertEquals(listOf(SpeechFiles.LIST), opened)
        assertFalse(files().hasOld())
    }

    @Test
    fun `files of others in the same folder are never touched`() {
        pack("old/model.bin" to big)
        files().install()
        onPhone("contacts.db").writeBytes(small)
        onPhone("old/notes.txt").writeBytes(small)
        pack("new/model.bin" to small)
        files().apply { assertEquals(SpeechFiles.State.Ready, install()); forgetOld() }
        assertFalse(onPhone("old/model.bin").exists())
        assertTrue(onPhone("contacts.db").exists())
        assertTrue(onPhone("old/notes.txt").exists())
    }

    @Test
    fun `big weights stay inside the app and take no second place`() {
        pack("a/graph.onnx" to small)
        inApp("a/weights.bin", big)
        free = 300L * 1024 * 1024
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertTrue(onPhone("a/graph.onnx").exists())
        assertFalse(onPhone("a/weights.bin").exists())
    }

    @Test
    fun `where that does not work they are unpacked, and deleted again once a newer version reads them from the app`() {
        pack("a/graph.onnx" to small)
        inApp("a/weights.bin", big)
        unpackAll = true
        assertEquals(SpeechFiles.State.Ready, files().install())
        assertArrayEquals(big, onPhone("a/weights.bin").readBytes())
        assertFalse(files().hasOld())
        unpackAll = false
        files().apply { assertEquals(SpeechFiles.State.Ready, install()); assertTrue(hasOld()); forgetOld() }
        assertFalse(onPhone("a/weights.bin").exists())
        assertTrue(onPhone("a/graph.onnx").exists())
    }
}
