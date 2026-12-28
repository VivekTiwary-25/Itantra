package com.chmod777.itantra.rules

import kotlin.math.abs

/** One message of the user to one person, as far as counting goes. */
class SentMessage(val atWallMs: Long, val state: State) {
    enum class State { WAITING, ARRIVED, GIVEN_UP }
}

/** Arrived: the other phone confirmed it. Waiting: it did not yet, also when something carries it already. */
data class MessageCount(val sent: Int, val arrived: Int, val waiting: Int) {
    companion object {
        fun of(messages: List<SentMessage>, sinceWallMs: Long): MessageCount {
            val counted = messages.filter { it.atWallMs >= sinceWallMs }
            return MessageCount(counted.size, counted.count { it.state == SentMessage.State.ARRIVED }, counted.count { it.state == SentMessage.State.WAITING })
        }
    }
}

/** What a range test wants to know about one connected phone. [messages] is null while it is not known whose phone it is. */
data class RangeFacts(val phy: LinkPhy, val signalDbm: Int?, val messages: MessageCount?)

/** Decides when these facts are worth a line in the test log, so that days of being connected do not fill it. */
class RangeLog {
    private class Written(val facts: RangeFacts, val atMs: Long)
    private val written = HashMap<String, Written>()

    fun isNews(link: String, facts: RangeFacts, nowMs: Long): Boolean {
        val before = written[link]
        val news = before == null || nowMs - before.atMs >= EVERY_MS || before.facts.phy != facts.phy || before.facts.messages != facts.messages ||
            moved(before.facts.signalDbm, facts.signalDbm)
        if (news) written[link] = Written(facts, nowMs)
        return news
    }

    private fun moved(before: Int?, now: Int?) = if (before == null || now == null) before != now else abs(before - now) >= SIGNAL_STEP_DB

    fun keepOnly(links: Set<String>) {
        written.keys.retainAll(links)
    }

    private companion object {
        const val EVERY_MS = 60_000L
        const val SIGNAL_STEP_DB = 5
    }
}
