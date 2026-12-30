package speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class ModelShelfTest {
    /** Like the engine: using it after it was freed, or freeing it twice, is the end. */
    private class Fake(val key: String, val cores: Int) {
        private var freed = false
        @Synchronized fun use(): String {
            check(!freed) { "$key used after it was freed" }
            return key
        }
        @Synchronized fun free() {
            check(!freed) { "$key freed twice" }
            freed = true
        }
    }

    private class FakeMemory : ModelShelf.Memory {
        @Volatile var forOne = true
        @Volatile var forTwo = true
        @Volatile var gone = false
        override fun against(key: String, freed: List<String>, second: Boolean) = if (if (second) forTwo else forOne) null else "too little"
        override fun hopeless(key: String, freed: List<String>) = gone
    }

    private val clock = AtomicLong(1_000_000)
    private val memory = FakeMemory()
    private val loads: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val told: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val inMemory = AtomicInteger()
    private val mostInMemory = AtomicInteger()
    /** Its file is missing. */
    @Volatile private var missing = ""
    @Volatile private var whileLoading: (String) -> Unit = {}

    private val shelf = ModelShelf<Fake>(
        load = { key, cores ->
            whileLoading(key)
            if (key == missing) null else Fake(key, cores).also { mostInMemory.accumulateAndGet(inMemory.incrementAndGet(), ::maxOf) }
        },
        free = { it.free(); inMemory.decrementAndGet() },
        keyOf = { it.key },
        now = { clock.get() },
        memory = memory,
        onLoaded = { model, _, ahead -> loads += "${model.key} ${model.cores} ${if (ahead) "ahead" else "sentence"}" },
        tell = { state, early, why -> told += "$state $early $why" },
    )

    private fun say(key: String): String? = shelf.sentence { shelf.take(key)?.use() }
    private fun ahead(vararg keys: String) = shelf.ahead { keys.toList() }
    private fun cannotSay(key: String) {
        try {
            say(key)
        } catch (_: SpeechNotLoaded) {
            return
        }
        fail("$key was written")
    }

    /** Runs [during] while [key] is being loaded early. */
    private fun whileLoadingEarly(key: String, wanted: () -> List<String>, during: () -> Unit) {
        val begun = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        whileLoading = { if (it == key) { begun.countDown(); goOn.await(5, TimeUnit.SECONDS) } }
        val loader = thread { shelf.ahead(wanted) }
        assertTrue(begun.await(5, TimeUnit.SECONDS))
        during()
        goOn.countDown()
        loader.join(5_000)
        assertFalse(loader.isAlive)
        whileLoading = {}
    }

    /** Runs [during] on a thread of its own in the middle of a sentence. It has to wait for the end of the sentence. */
    private fun inTheMiddleOfASentence(key: String, during: () -> Unit) {
        val speaking = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val speaker = thread {
            runCatching {
                shelf.sentence {
                    val model = shelf.take(key)!!
                    speaking.countDown()
                    goOn.await(5, TimeUnit.SECONDS)
                    model.use()
                }
            }.onFailure { errors.add(it) }
        }
        assertTrue(speaking.await(5, TimeUnit.SECONDS))
        val other = thread { during() }
        other.join(30)
        assertTrue("it is waiting", other.isAlive)
        goOn.countDown()
        speaker.join(5_000)
        other.join(5_000)
        assertEquals(emptyList<Throwable>(), errors.toList())
    }

    @Test
    fun `normally exactly one model is kept`() {
        ahead("en", "ic-hi")
        assertEquals(listOf("en 2 ahead"), loads)
        say("en")
        say("ic-hi")
        assertEquals(1, shelf.count)
        say("en")
        assertEquals(listOf("en 2 ahead", "ic-hi 2 sentence", "en 2 sentence"), loads)
        assertEquals("the old one goes before the new one comes", 1, mostInMemory.get())
        assertEquals("ahead true ok", told[0])
        assertEquals("it was there early", "sentence true ok", told[1])
        assertEquals("sentence false ok", told[2])
    }

    @Test
    fun `high performance keeps one of each family, the chosen one first`() {
        shelf.fast = true
        ahead("ic-hi", "en")
        assertEquals(listOf("ic-hi 4 ahead", "en 4 ahead"), loads)
        repeat(3) { say("en"); say("ic-hi") }
        assertEquals(2, loads.size)
        assertFalse(shelf.oneKept.value)
    }

    @Test
    fun `a second Indian language replaces the first`() {
        shelf.fast = true
        ahead("ic-hi", "en")
        say("ic-ta")
        assertEquals(2, shelf.count)
        ahead("ic-kn", "en")
        assertEquals(listOf("ic-hi 4 ahead", "en 4 ahead", "ic-ta 4 sentence", "ic-kn 4 ahead"), loads)
        assertEquals(2, mostInMemory.get())
    }

    @Test
    fun `the switch loads again with the right number of cores`() {
        ahead("en", "ic-hi")
        shelf.fast = true
        say("en")
        assertEquals("a sentence does not wait for that", 1, loads.size)
        ahead("en", "ic-hi")
        shelf.fast = false
        ahead("en", "ic-hi")
        assertEquals(listOf("en 2 ahead", "en 4 ahead", "ic-hi 4 ahead", "en 2 ahead"), loads)
        assertEquals(1, shelf.count)
    }

    @Test
    fun `switched off in the background, the one used last stays`() {
        shelf.fast = true
        ahead("en", "ic-hi")
        say("ic-hi")
        shelf.fast = false
        ahead()
        assertEquals(1, shelf.count)
        say("ic-hi")
        assertEquals(2, loads.size)
    }

    // ---------------------------------------------------------------- without loading at the start

    @Test
    fun `without loading at start only a sentence loads a model`() {
        shelf.early = false
        ahead("en")
        ahead("ic-hi")
        assertEquals("not at the start, and not when a language is picked", 0, loads.size)
        assertEquals("told once", listOf("ahead false switch off"), told)
        assertEquals("ic-hi", say("ic-hi"))
        assertEquals(listOf("ic-hi 2 sentence"), loads)
    }

    @Test
    fun `without loading at start a model goes after a minute without use`() {
        shelf.early = false
        assertNull("there is nothing to look at", shelf.letGoIdle())
        say("en")
        clock.addAndGet(59_000)
        assertEquals(1_000L, shelf.letGoIdle())
        assertEquals(1, shelf.count)
        say("en")
        clock.addAndGet(59_999)
        assertEquals("the minute began again", 1L, shelf.letGoIdle())
        clock.addAndGet(1)
        assertNull(shelf.letGoIdle())
        assertEquals(0, shelf.count)
        assertEquals("let go false not used", told.last())
        assertEquals("en", say("en"))
    }

    @Test
    fun `a model in use does not go, however long the sentence takes`() {
        shelf.early = false
        var again: Long? = null
        inTheMiddleOfASentence("en") {
            clock.addAndGet(10 * 60_000)
            again = shelf.letGoIdle()
        }
        assertEquals(60_000L, again)
        assertEquals(1, shelf.count)
    }

    @Test
    fun `with loading at start an unused model stays`() {
        ahead("en")
        clock.addAndGet(60 * 60_000)
        assertNull(shelf.letGoIdle())
        assertEquals(1, shelf.count)
    }

    @Test
    fun `in the background an unused model goes after a minute, and a used one stays`() {
        ahead("en")
        clock.addAndGet(59_000)
        assertEquals(1_000L, shelf.letGoIdle(away = true))
        say("en")
        clock.addAndGet(59_000)
        assertEquals(1_000L, shelf.letGoIdle(away = true))
        clock.addAndGet(1_000)
        assertNull(shelf.letGoIdle(away = true))
        assertEquals(0, shelf.count)
        ahead("en")
        assertEquals("back in front", 1, shelf.count)
    }

    /** Before, the one that worked was freed first, and then the new one was refused. */
    @Test
    fun `a refused sentence does not cost the model that was there`() {
        assertEquals("en", say("en"))
        memory.gone = true
        cannotSay("ic-hi")
        assertEquals(1, shelf.count)
        assertEquals("en", say("en"))
    }

    @Test
    fun `high performance has no effect without loading at start`() {
        shelf.early = false
        shelf.fast = true
        ahead("en", "ic-hi")
        say("en")
        say("ic-hi")
        assertEquals(listOf("en 2 sentence", "ic-hi 2 sentence"), loads)
        assertEquals(1, mostInMemory.get())
    }

    @Test
    fun `loading at start is switched off and on while a model is loading`() {
        whileLoadingEarly("en", { listOf("en") }) { shelf.early = false }
        assertEquals(1, shelf.count)
        ahead("ic-hi")
        assertEquals(listOf("en 2 ahead"), loads)
        clock.addAndGet(60_000)
        shelf.letGoIdle()
        assertEquals(0, shelf.count)
        shelf.early = true
        ahead("ic-hi")
        assertEquals(listOf("en 2 ahead", "ic-hi 2 ahead"), loads)
    }

    @Test
    fun `switched off while the first of two is loading, the second does not come`() {
        shelf.fast = true
        whileLoadingEarly("en", { listOf("en", "ic-hi") }) { shelf.early = false }
        assertEquals(listOf("en 4 ahead"), loads)
        assertEquals("it had more cores than it may have now", 0, shelf.count)
    }

    // ---------------------------------------------------------------- little memory

    @Test
    fun `with little memory nothing is loaded at the start, and speaking still works`() {
        memory.forOne = false
        ahead("en")
        ahead("en")
        assertEquals(0, loads.size)
        assertEquals("told once", listOf("ahead false too little"), told)
        assertEquals("en", say("en"))
        ahead("ic-hi")
        assertEquals("nothing is lost for a model that cannot come", "en", say("en"))
        assertEquals(1, loads.size)
    }

    @Test
    fun `without room for two there is one, and the page can say so`() {
        shelf.fast = true
        memory.forTwo = false
        ahead("en", "ic-hi")
        assertEquals(1, shelf.count)
        assertTrue(shelf.oneKept.value)
        say("ic-hi")
        assertEquals(1, mostInMemory.get())
        shelf.fast = false
        ahead("ic-hi", "en")
        assertFalse(shelf.oneKept.value)
    }

    @Test
    fun `memory gets low while waiting, and everything goes until somebody speaks`() {
        shelf.fast = true
        ahead("ic-hi", "en")
        shelf.memoryIsLow()
        shelf.letGo(onlyUnused = false)
        assertEquals(0, shelf.count)
        assertTrue(shelf.oneKept.value)
        assertEquals("let go true low memory", told.last())
        ahead("ic-hi", "en")
        assertEquals("not at once again", 0, shelf.count)
        assertEquals("en", say("en"))
        say("ic-hi")
        assertEquals("one at a time for now", 1, shelf.count)
    }

    @Test
    fun `five minutes after low memory models are loaded early again`() {
        shelf.fast = true
        shelf.memoryIsLow()
        clock.addAndGet(ModelShelf.CALM_MS - 1)
        ahead("en", "ic-hi")
        assertEquals(0, shelf.count)
        clock.addAndGet(1)
        ahead("en", "ic-hi")
        assertEquals(2, shelf.count)
        assertFalse(shelf.oneKept.value)
    }

    @Test
    fun `while somebody is speaking only the unused one goes`() {
        shelf.fast = true
        ahead("ic-hi", "en")
        say("en")
        repeat(2) { shelf.letGo(onlyUnused = true) }
        assertEquals(1, shelf.count)
        say("en")
        assertEquals("English is still there", 2, loads.size)
    }

    @Test
    fun `memory gets low in the middle of a sentence, which is written first`() {
        ahead("en")
        inTheMiddleOfASentence("en") {
            shelf.memoryIsLow()
            shelf.letGo(onlyUnused = false)
        }
        assertEquals(0, shelf.count)
    }

    @Test
    fun `a load that fails is reported, and the next sentence tries again`() {
        for (problem in listOf(OutOfMemoryError("test"), IllegalStateException("test"))) {
            whileLoading = { throw problem }
            cannotSay("en")
            assertEquals("sentence false failed", told.last())
            assertEquals(0, shelf.waiting)
            whileLoading = {}
            assertEquals("en", say("en"))
            shelf.clear()
        }
    }

    @Test
    fun `a load at the start that fails is not repeated at once`() {
        whileLoading = { throw OutOfMemoryError("test") }
        ahead("en")
        assertEquals("ahead false failed", told.last())
        whileLoading = {}
        ahead("en")
        assertEquals(0, loads.size)
        assertEquals("en", say("en"))
    }

    @Test
    fun `clearly too little memory stops a load, but not a model that is there`() {
        say("en")
        memory.gone = true
        assertEquals("en", say("en"))
        cannotSay("ic-hi")
        assertEquals("sentence false too little", told.last())
        memory.gone = false
        assertEquals("ic-hi", say("ic-hi"))
    }

    @Test
    fun `a model that is not on the phone is no failure`() {
        shelf.fast = true
        missing = "ic-hi"
        ahead("ic-hi", "en")
        assertEquals("without the chosen one the other is not loaded either", 0, shelf.count)
        ahead("en", "ic-hi")
        assertNull(say("ic-hi"))
        assertEquals("en", say("en"))
        missing = ""
        assertEquals("ic-hi", say("ic-hi"))
    }

    // ---------------------------------------------------------------- several threads

    @Test
    fun `after quick changes only the last language is loaded`() {
        val wanted = Collections.synchronizedList(mutableListOf("ic-hi"))
        whileLoadingEarly("ic-hi", { listOf(wanted[0]) }) { for (key in listOf("ic-ta", "ic-te", "en")) wanted[0] = key }
        assertEquals(listOf("ic-hi 2 ahead", "en 2 ahead"), loads)
    }

    @Test
    fun `a sentence during a load is written, and goes before the next load`() {
        shelf.fast = true
        val written = ConcurrentLinkedQueue<String>()
        var speaker: Thread? = null
        whileLoadingEarly("ic-ta", { listOf("ic-ta", "en") }) {
            speaker = thread { say("en")?.let { written.add(it) } }
            val until = System.nanoTime() + 5_000_000_000
            while (shelf.waiting == 0 && System.nanoTime() < until) Thread.sleep(1)
        }
        speaker!!.join(5_000)
        assertEquals(listOf("en"), written.toList())
        assertEquals(listOf("ic-ta 4 ahead", "en 4 sentence"), loads)
    }

    @Test
    fun `many threads at once never use a freed model`() {
        val keys = listOf("en", "en+names", "ic-hi", "ic-ta")
        val errors = ConcurrentLinkedQueue<Throwable>()
        fun worker(seed: Long, work: (java.util.Random) -> Unit) = thread {
            val random = java.util.Random(seed)
            repeat(400) { runCatching { work(random) }.onFailure { errors.add(it) } }
        }
        val threads = listOf(
            worker(1) { r -> keys[r.nextInt(4)].let { assertEquals(it, say(it)) } },
            worker(2) { r -> keys[r.nextInt(4)].let { assertEquals(it, say(it)) } },
            worker(3) { r -> ahead(keys[r.nextInt(2)], keys[2 + r.nextInt(2)]) },
            worker(4) { r -> shelf.fast = r.nextBoolean(); shelf.early = r.nextInt(4) > 0; memory.forTwo = r.nextInt(4) > 0 },
            worker(5) { r -> clock.addAndGet(ModelShelf.CALM_MS / 2); if (r.nextInt(5) == 0) shelf.memoryIsLow(); shelf.letGo(r.nextBoolean()); shelf.letGoIdle() },
        )
        threads.forEach { it.join(20_000) }
        assertTrue("nobody hangs", threads.none { it.isAlive })
        assertEquals(emptyList<Throwable>(), errors.toList())
        assertTrue(mostInMemory.get() <= 2)
        shelf.clear()
        assertEquals("everything was freed", 0, inMemory.get())
    }

    // ---------------------------------------------------------------- the numbers

    private fun phone(free: Long, low: Boolean = false, lowRam: Boolean = false) = SpeechMemory.Phone(free, thresholdMb = 200, low = low, lowRam = lowRam)

    @Test
    fun `loading early needs room for the model and a reserve`() {
        assertNull(SpeechMemory.against("en", emptyList(), second = false, phone = phone(920)))
        assertEquals("too little", SpeechMemory.against("en", emptyList(), second = false, phone = phone(919)))
        assertNull("what goes makes room", SpeechMemory.against("en+names", listOf("ic-hi"), second = false, phone = phone(440)))
        assertNull(SpeechMemory.against("ic-ta", emptyList(), second = true, phone = phone(1180)))
        assertEquals("too little", SpeechMemory.against("ic-ta", emptyList(), second = true, phone = phone(1179)))
        assertEquals("too little", SpeechMemory.against("en", emptyList(), second = false, phone = phone(4000, low = true)))
        assertEquals("low ram device", SpeechMemory.against("en", emptyList(), second = false, phone = phone(4000, lowRam = true)))
    }

    @Test
    fun `a sentence is refused only when Android says so and the model does not fit`() {
        assertFalse(SpeechMemory.hopeless("en", emptyList(), phone(100)))
        assertFalse(SpeechMemory.hopeless("en", emptyList(), phone(520, low = true)))
        assertTrue(SpeechMemory.hopeless("en", emptyList(), phone(519, low = true)))
        assertFalse("what goes makes room", SpeechMemory.hopeless("en", listOf("ic-hi"), phone(40, low = true)))
        assertFalse(SpeechMemory.hopeless("en", emptyList(), phone(600, lowRam = true)))
    }

    @Test
    fun `what Android says about memory`() {
        for (level in listOf(10, 15, 60, 80)) assertEquals(SpeechMemory.LetGo.ALL, SpeechMemory.onTrim(level))
        assertEquals(SpeechMemory.LetGo.UNUSED, SpeechMemory.onTrim(40))
        assertEquals("only no longer on the screen", SpeechMemory.LetGo.NOTHING, SpeechMemory.onTrim(20))
        assertEquals(1500L, SpeechMemory.peakMb(listOf("VmPeak:\t 9000000 kB", "VmHWM:\t 1536000 kB")))
        assertNull(SpeechMemory.peakMb(emptyList()))
    }
}
