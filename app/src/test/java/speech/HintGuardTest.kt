package speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HintGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private val note get() = File(folder.root, "hints/trying")
    /** What an app that was just started knows: only the note on the disk. */
    private fun started(version: String = "4") = HintGuard(note, version)

    @Test
    fun `when it works, nothing is left behind`() {
        val guard = started()
        assertTrue(guard.mayTry())
        guard.begin()
        guard.worked()
        assertFalse(note.exists())
        assertTrue(started().mayTry())
    }

    @Test
    fun `after the app ended twice in the middle of it, hints stay off`() {
        started().begin()
        assertTrue("once may have been the user, or Android", started().mayTry())
        started().begin()
        assertFalse(started().mayTry())
    }

    @Test
    fun `a new version, or the switch, gives it another chance`() {
        repeat(2) { started().begin() }
        assertFalse(started().mayTry())
        assertTrue(started("5").mayTry())
        started().forget()
        assertTrue(started().mayTry())
    }

    @Test
    fun `a failure that could be caught counts at once`() {
        val guard = started()
        guard.begin()
        guard.failed()
        assertFalse(started().mayTry())
    }

    @Test
    fun `a broken note never stops speech`() {
        note.parentFile!!.mkdirs()
        note.writeText("nonsense")
        assertTrue(started().mayTry())
        note.delete()
        note.mkdirs()
        started().run { begin(); worked(); failed(); mayTry() }
    }
}
