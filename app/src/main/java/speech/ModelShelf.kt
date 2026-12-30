package speech

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Somebody spoke, and the model for it cannot be loaded now. The next sentence tries again. */
class SpeechNotLoaded(cause: Throwable? = null) : Exception(cause)

/**
 * Which speech models are in memory. There are two families, English ("en", "en+names") and the Indian languages
 * ("ic-hi", "ic-ta" and so on), and never two models of one family. Normally there is one model in all, with
 * [fast] one of each family.
 *
 * Everything that loads, uses or frees a model holds one lock, because the engine ends the whole app when a model is
 * used after it was freed. Plain Kotlin, no Android.
 */
class ModelShelf<M : Any>(
    private val load: (key: String, cores: Int) -> M?,
    private val free: (M) -> Unit,
    /** What was really loaded. It may be "en" where "en+names" was asked for. */
    private val keyOf: (M) -> String,
    private val now: () -> Long,
    private val memory: Memory,
    private val onLoaded: (model: M, tookMs: Long, ahead: Boolean) -> Unit = { _, _, _ -> },
    /** For the test log: "ahead", "sentence" or "let go", whether the model is or was loaded early, and why. */
    private val tell: (state: String, early: Boolean, why: String) -> Unit = { _, _, _ -> },
) {
    interface Memory {
        /** Why [key] must not be loaded early, or as the [second] model, once those in [freed] are gone. Null: it may. */
        fun against(key: String, freed: List<String>, second: Boolean): String?

        /** Not even a sentence can have this model now, also when those in [freed] are gone. */
        fun hopeless(key: String, freed: List<String>): Boolean
    }

    private class Slot<M>(val key: String, val model: M, val cores: Int, val early: Boolean, var used: Boolean)

    // Fair, so that letting go gets its turn between two sentences.
    private val lock = ReentrantLock(true)
    private val quiet = lock.newCondition()
    private val sentences = AtomicInteger()
    private val slots = mutableListOf<Slot<M>>()
    /** The family used last, or chosen after that. */
    private var last = ""
    private var usedAt = 0L
    /** Why nothing was loaded early the last time, so that it is told once. */
    private var toldWhy = ""
    @Volatile private var lowAt: Long? = null

    /** "Load speech at start". Off: a model comes with the first sentence, and goes when it was not used for a minute. */
    @Volatile var early = true

    /** "High performance": one model of each family, on more cores. Without effect when [early] is off. */
    @Volatile var fast = false
    private val both get() = early && fast

    private val mutableOneKept = MutableStateFlow(false)
    /** Both were wanted, and there is not enough memory for that. */
    val oneKept: StateFlow<Boolean> = mutableOneKept

    val count: Int get() = lock.withLock { slots.size }

    /** Sentences that are being written or wait for it. */
    internal val waiting: Int get() = sentences.get()

    /** Runs [block], which may [take] a model and use it until it returns. Goes before all early loading that has not begun. */
    fun <R> sentence(block: () -> R): R {
        sentences.incrementAndGet()
        lock.lock()
        try {
            return block()
        } finally {
            usedAt = now()
            if (sentences.decrementAndGet() == 0) quiet.signalAll()
            lock.unlock()
        }
    }

    /** The model for a sentence, loaded if need be. Only valid inside [sentence]. Null when it is not on the phone. */
    fun take(key: String): M? = lock.withLock {
        val two = both
        last = family(key)
        // One with the wrong number of cores is still quicker than loading it again now.
        val there = slots.firstOrNull { it.key == key }
        if (there != null) {
            if (!two) drop { it !== there }
            if (!there.used) tell("sentence", there.early, "ok")
            there.used = true
            there.model
        } else {
            put(key, two, keepOther = othersStay(key, two), ahead = false)
        }
    }

    /**
     * Loads early, one after the other. [wanted] gives the keys, the chosen one first. It is asked anew before every
     * load, so after quick changes only the last choice is loaded.
     */
    fun ahead(wanted: () -> List<String>) {
        val tried = mutableSetOf<String>()
        while (lock.withLock { step(wanted, tried) }) Unit
    }

    /** True when there may be more to do. Between two steps a sentence gets the lock. */
    private fun step(wanted: () -> List<String>, tried: MutableSet<String>): Boolean {
        while (sentences.get() > 0) quiet.awaitUninterruptibly()
        val two = both
        if (!two) {
            mutableOneKept.value = false
            if (slots.size > 1) drop { family(it.key) != last }
        }
        if (!early) {
            drop { it.cores != cores(two) }
            return notEarly("switch off")
        }
        val keys = wanted()
        val chosen = keys.firstOrNull() ?: return false
        last = family(chosen)
        if (!ready(chosen, two) && tried.add(chosen)) {
            if (!calm()) return notEarly("was low")
            val keepOther = othersStay(chosen, two)
            val freed = slots.filter { !keepOther || family(it.key) == last }.map { it.key }
            val against = memory.against(chosen, freed, false)
            return if (against != null) notEarly(against) else putEarly(chosen, two, keepOther)
        }
        if (!two || slots.none { family(it.key) == last }) return false
        val other = keys.firstOrNull { family(it) != last } ?: return false
        if (ready(other, two) || !tried.add(other)) return false
        return othersStay(other, two) && putEarly(other, two, keepOther = true)
    }

    private fun notEarly(why: String): Boolean {
        if (why != toldWhy) tell("ahead", false, why)
        toldWhy = why
        return false
    }

    /** A failure here is no reason to try at once again. Whoever speaks tries again. */
    private fun putEarly(key: String, two: Boolean, keepOther: Boolean): Boolean = try {
        put(key, two, keepOther, ahead = true)
        true
    } catch (_: SpeechNotLoaded) {
        memoryIsLow()
        false
    }

    /** From any thread, and never waits. For some minutes nothing is loaded early. Call [letGo] from a thread that may wait. */
    fun memoryIsLow() { lowAt = now() }

    /**
     * Frees everything while nobody speaks. With [onlyUnused], or when a sentence is waiting, the model used last stays.
     * Waits until a running sentence is written.
     */
    fun letGo(onlyUnused: Boolean): Unit = lock.withLock {
        val all = !onlyUnused && sentences.get() == 0
        val before = slots.size
        val wasEarly = slots.any { it.early }
        drop { all || family(it.key) != last }
        if (slots.size < before) {
            if (both) mutableOneKept.value = true
            tell("let go", wasEarly, "low memory")
        }
    }

    /** With [early] off, or with the app [away] in the background, frees models not used for a minute. Gives back after how long to look again, or null. */
    fun letGoIdle(away: Boolean = false): Long? = lock.withLock {
        if (early && !away || slots.isEmpty()) return@withLock null
        if (sentences.get() > 0) return@withLock IDLE_MS
        val left = usedAt + IDLE_MS - now()
        if (left > 0) return@withLock left
        val wasEarly = slots.any { it.early }
        drop { true }
        tell("let go", wasEarly, "not used")
        null
    }

    /** Frees everything. */
    fun clear() = lock.withLock { drop { true } }

    private fun calm() = lowAt.let { it == null || now() - it >= CALM_MS }

    private fun ready(key: String, two: Boolean) = slots.any { it.key == key && it.cores == cores(two) }

    /** Whether a model of the other family may stay in memory beside [key]. */
    private fun othersStay(key: String, two: Boolean): Boolean {
        if (!two) return false
        if (slots.none { family(it.key) != family(key) }) return true
        val freed = slots.filter { family(it.key) == family(key) }.map { it.key }
        return (calm() && memory.against(key, freed, true) == null).also { mutableOneKept.value = !it }
    }

    private fun put(key: String, two: Boolean, keepOther: Boolean, ahead: Boolean): M? {
        val going: (Slot<M>) -> Boolean = { !keepOther || family(it.key) == family(key) }
        val state = if (ahead) "ahead" else "sentence"
        // Asked first: a sentence that is refused must not cost the model that is there.
        if (!ahead && memory.hopeless(key, slots.filter(going).map { it.key })) {
            tell(state, false, "too little")
            throw SpeechNotLoaded()
        }
        drop(going)
        val started = now()
        val model = try {
            load(key, cores(two))
        } catch (e: Throwable) { // an OutOfMemoryError too: messages and SOS go on
            tell(state, false, "failed")
            throw SpeechNotLoaded(e)
        }
        if (model == null) return null
        slots += Slot(keyOf(model), model, cores(two), early = ahead, used = !ahead)
        usedAt = now()
        tell(state, ahead, "ok")
        toldWhy = ""
        onLoaded(model, now() - started, ahead)
        return model
    }

    /** Off the shelf first, so that nothing is ever freed twice. */
    private fun drop(which: (Slot<M>) -> Boolean) {
        val going = slots.filter(which)
        slots.removeAll(going)
        going.forEach { free(it.model) }
    }

    companion object {
        /** So long after memory was low nothing is loaded early, and there is only one model. */
        const val CALM_MS = 5 * 60_000L
        const val IDLE_MS = 60_000L

        fun family(key: String) = key.substringBefore('-').substringBefore('+')
        fun cores(both: Boolean) = if (both) 4 else 2
    }
}
