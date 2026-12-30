package com.chmod777.itantra.rules

/**
 * A search can die without a word from Android. One that has heard nothing for a long time is started
 * anew: with nobody around that costs next to nothing. The clock has to go on while the phone sleeps.
 */
fun searchIsQuiet(nowMs: Long, startedAtMs: Long, heardAtMs: Long?, config: PlanConfig): Boolean =
    nowMs - maxOf(startedAtMs, heardAtMs ?: startedAtMs) > config.searchQuietMs
