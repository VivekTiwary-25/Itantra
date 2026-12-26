package com.chmod777.itantra.live

import com.chmod777.itantra.rules.PlanConfig

/** What travels between two people about a live session. Sealed like every message, also through other phones. */
enum class LiveSignal(val wire: Int) {
    /** An ordinary message, spoken inside the session. */
    SAY(0),
    INVITE(1),
    JOIN(2),
    HERE(3),
    LEAVE(4);

    companion object {
        fun fromWire(value: Long): LiveSignal? = entries.firstOrNull { it.wire.toLong() == value }
    }
}

enum class LiveEnd { YOU_LEFT, THEY_LEFT, NOT_NOW, NO_ANSWER, MISSED, LOST }

sealed interface LiveState {
    data object Idle : LiveState

    sealed interface With : LiveState {
        val person: String
        val id: String
    }

    data class Calling(override val person: String, override val id: String, val sinceMs: Long) : With
    data class Invited(override val person: String, override val id: String, val sinceMs: Long) : With
    data class Open(override val person: String, override val id: String, val sinceMs: Long, val heardMs: Long, val reachable: Boolean = true) : With
}

/**
 * One live session at a time, and only once both people have said yes. Plain Kotlin: signals and
 * time come in, [Send] goes out. Not safe to call from several threads.
 */
class LiveCall(private val config: PlanConfig = PlanConfig.DEFAULT, private val newId: () -> String) {
    data class Send(val person: String, val id: String, val signal: LiveSignal)
    data class Ended(val person: String, val why: LiveEnd)

    var state: LiveState = LiveState.Idle
        private set
    private var saidMs = 0L

    /** A sentence that was long on its way would only confuse if it were spoken now. It is shown, with its time. */
    fun speaksAloud(ageMs: Long) = ageMs <= config.liveSpeakWithinMs

    /** Sessions that are over. A late signal about one of them must not bring it back. */
    private val over = LinkedHashSet<String>()

    private val mutableEnded = ArrayDeque<Ended>()
    /** Hands over what has ended since the last call. */
    fun takeEnded(): List<Ended> = mutableEnded.toList().also { mutableEnded.clear() }

    fun call(person: String, nowMs: Long): List<Send> {
        when (val now = state) {
            is LiveState.Invited -> if (now.person == person) return join(nowMs)
            is LiveState.With -> if (now.person == person) return emptyList()
            LiveState.Idle -> Unit
        }
        val leaving = leave()
        val id = newId()
        state = LiveState.Calling(person, id, nowMs)
        return leaving + Send(person, id, LiveSignal.INVITE)
    }

    fun join(nowMs: Long): List<Send> {
        val invited = state as? LiveState.Invited ?: return emptyList()
        return open(invited.person, invited.id, nowMs)
    }

    /** Hang up, stop calling, or "not now". */
    fun leave(): List<Send> {
        val now = state as? LiveState.With ?: return emptyList()
        end(LiveEnd.YOU_LEFT)
        return listOf(Send(now.person, now.id, LiveSignal.LEAVE))
    }

    fun onSignal(person: String, id: String, signal: LiveSignal, nowMs: Long): List<Send> {
        val now = state
        val same = now is LiveState.With && now.person == person && now.id == id
        return when (signal) {
            LiveSignal.LEAVE -> {
                if (same) end(if (now is LiveState.Open) LiveEnd.THEY_LEFT else if (now is LiveState.Calling) LiveEnd.NOT_NOW else LiveEnd.MISSED) else forget(id)
                emptyList()
            }
            LiveSignal.INVITE -> when {
                id in over -> emptyList()
                now is LiveState.Open && same -> listOf(Send(person, id, LiveSignal.JOIN))
                // Both asked at the same moment. Both phones pick the same one of the two sessions.
                now is LiveState.Calling && now.person == person -> open(person, minOf(now.id, id), nowMs).also { forget(maxOf(now.id, id)) }
                now is LiveState.Invited && now.person == person -> { forget(now.id); state = now.copy(id = id); emptyList() }
                now is LiveState.With && now.person != person -> {
                    forget(id)
                    mutableEnded += Ended(person, LiveEnd.MISSED)
                    listOf(Send(person, id, LiveSignal.LEAVE))
                }
                else -> {
                    // Their app lost the old session. The microphone must not open again without a new yes.
                    if (now is LiveState.Open) end(LiveEnd.LOST)
                    state = LiveState.Invited(person, id, nowMs)
                    emptyList()
                }
            }
            LiveSignal.JOIN, LiveSignal.HERE, LiveSignal.SAY -> if (heard(person, id, nowMs)) emptyList() else listOf(Send(person, id, LiveSignal.LEAVE))
        }
    }

    /** True when it belongs to the session that is open here, and so may be played aloud. */
    fun heard(person: String, id: String, nowMs: Long): Boolean {
        val now = state
        if (id in over || now !is LiveState.With || now.person != person) return false
        if (now is LiveState.Open && now.id == id) {
            state = now.copy(heardMs = nowMs, reachable = true)
            return true
        }
        // They are in already. Only a session this user asked for may open by that.
        if (now is LiveState.Calling && id <= now.id) {
            if (id != now.id) forget(now.id)
            state = LiveState.Open(person, id, nowMs, nowMs)
            return true
        }
        return false
    }

    /** This user's own words also tell the other phone that they are there. */
    fun onSaid(nowMs: Long) { saidMs = nowMs }

    fun tick(nowMs: Long): List<Send> = when (val now = state) {
        LiveState.Idle -> emptyList()
        is LiveState.Calling -> if (nowMs - now.sinceMs < config.liveInviteMs) emptyList() else {
            end(LiveEnd.NO_ANSWER)
            listOf(Send(now.person, now.id, LiveSignal.LEAVE))
        }
        is LiveState.Invited -> { if (nowMs - now.sinceMs >= config.liveInviteMs) end(LiveEnd.MISSED); emptyList() }
        is LiveState.Open -> {
            val silent = nowMs - now.heardMs
            if (silent >= config.liveEndMs) {
                end(LiveEnd.LOST)
                listOf(Send(now.person, now.id, LiveSignal.LEAVE))
            } else {
                state = now.copy(reachable = silent < config.liveSilentMs)
                if (nowMs - saidMs < config.liveBeatMs) emptyList() else {
                    saidMs = nowMs
                    listOf(Send(now.person, now.id, LiveSignal.HERE))
                }
            }
        }
    }

    /** The person was blocked or removed. Nothing more is sent to them. */
    fun onPersonGone(person: String) { if ((state as? LiveState.With)?.person == person) end(LiveEnd.YOU_LEFT) }

    private fun open(person: String, id: String, nowMs: Long): List<Send> {
        state = LiveState.Open(person, id, nowMs, nowMs)
        saidMs = nowMs
        return listOf(Send(person, id, LiveSignal.JOIN))
    }

    private fun end(why: LiveEnd) {
        val now = state as? LiveState.With ?: return
        forget(now.id)
        state = LiveState.Idle
        mutableEnded += Ended(now.person, why)
    }

    private fun forget(id: String) {
        over += id
        if (over.size > MAX_OVER) over.remove(over.first())
    }

    private companion object { const val MAX_OVER = 64 }
}
