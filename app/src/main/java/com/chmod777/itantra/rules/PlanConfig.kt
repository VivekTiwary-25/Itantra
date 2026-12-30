package com.chmod777.itantra.rules

/**
 * Every tunable number that decides how the app behaves towards people, in one place.
 * Wire formats and radio limits live in `ProtocolConfig`; nothing here changes a frame.
 *
 * Plain Kotlin with no Android imports, so the same rules run on a phone and in a simulation.
 */
data class PlanConfig(
    // --- A helper's promise has a time limit ---
    /** The helper is asked "Still going?" this long after accepting, and after each yes. */
    val helperPromptAfterMs: Long = 3 * MINUTE,
    /** No answer to that question for this long releases the helper. */
    val helperAnswerWindowMs: Long = 1 * MINUTE,
    /** A lost connection becomes "out of contact" after this long, and asking starts again. */
    val helperOutOfContactAfterMs: Long = 1 * MINUTE,

    /** Nobody who has not arrived by now keeps others away any longer, however often they say "still going". All their accepts count together. */
    val helperMaxMs: Long = 20 * MINUTE,
    /** From here on the person who asked is offered "Ask other people". */
    val offerOthersMs: Long = 5 * MINUTE,
    /**
     * After "Ask other people", phones that had the SOS before go first for this long. An accept from the
     * helper who was let go, or from a phone that only now turned up, waits until then. Shorter than
     * [acceptReachMs], so nobody is told that they could not get through.
     */
    val othersFirstMs: Long = 45 * SECOND,

    /** An accept that cannot get through is given up after this long, so the helper can choose again. */
    val acceptReachMs: Long = 1 * MINUTE,

    // --- Signal, shown only as strong, medium or weak ---
    val signalStrongDbm: Int = -65,
    val signalMediumDbm: Int = -80,

    // --- Asking ---
    /** How long the SOS button must be held. */
    val sosHoldMs: Long = 5 * SECOND,
    /** How long an SOS actively asks people before it only signals quietly. */
    val sosAskingMs: Long = 15 * MINUTE,

    /** Normal phones asked at the start. First responders are always asked at once, all of them. */
    val askFirstNormal: Int = 3,
    val askWiderAtMs: Long = 10 * SECOND,
    val askWiderNormal: Int = 8,
    val askMoreAtMs: Long = 40 * SECOND,
    val askMoreEveryMs: Long = 30 * SECOND,
    val askMoreNormal: Int = 5,
    /** A phone that has not confirmed receiving the SOS by now makes way for another one. */
    val askReachMs: Long = 20 * SECOND,
    /** Signals can be faked. One that is not a real connection by now no longer takes the turn of a connected phone. */
    val askProveMs: Long = 6 * SECOND,
    /** ...and may be tried again after this long. It still has not been asked. */
    val askRetryMs: Long = 1 * MINUTE,
    /** Phones being reached at the same moment. Anyone can fake a signal, and there are only a few connections. */
    val askAtOnce: Int = 12,

    // --- The order of the incoming list ---
    /** A helper who has not arrived after this long no longer counts as "on the way". */
    val helperSlowAfterMs: Long = 5 * MINUTE,
    /** Waiting this long moves a person up one signal band. */
    val waitPerBandMs: Long = 3 * MINUTE,

    // --- SOS sounds, normal user ---
    val sosSoundGapMs: Long = 1 * MINUTE,
    val sosSoundsPerWindow: Int = 3,
    val sosSoundWindowMs: Long = 15 * MINUTE,
    /** Another SOS from the same person this soon after one that made a sound updates the notification silently. Not longer: it may mean that things got worse. */
    val samePersonQuietMs: Long = 5 * MINUTE,
    val muteAllSosMs: Long = 60 * MINUTE,
    /** So many SOS are remembered, also over a restart, so that none of them makes its sound twice. */
    val sosSoundsRemembered: Int = 500,

    // --- SOS alarm, first responder ---
    val alarmSecondAfterMs: Long = 1 * MINUTE,
    val alarmThenEveryMs: Long = 3 * MINUTE,
    val alarmForMs: Long = 15 * MINUTE,
    val alarmNewPeopleGapMs: Long = 1 * MINUTE,
    val helpingToneMs: Long = 2 * SECOND,
    /** How long one ring of the alarm lasts. */
    val alarmRingMs: Long = 30 * SECOND,
    /** Of the phone's loudest alarm volume. */
    val alarmVolumePercent: Int = 100,
    /** The light with the first ring, about five flashes in four seconds. Together never less than 750, see [SosLight]. */
    val flashOnMs: Long = 250,
    val flashOffMs: Long = 550,

    // --- Message sounds ---
    val personQuietMs: Long = 60 * SECOND,
    val appSounds: Int = 5,
    val appSoundWindowMs: Long = 3 * MINUTE,
    val burstVibrateEveryMs: Long = 1 * MINUTE,
    val burstEndsAfterMs: Long = 3 * MINUTE,
    /** Burst mode ends when fewer than this many messages came in during that time. */
    val burstEndsBelow: Int = 3,

    // --- A priority person's ring ---
    val ringForMs: Long = 1 * MINUTE,
    val ringPauseMs: Long = 2 * MINUTE,
    val ringTimes: Int = 5,
    /** Of the phone's loudest alarm volume. */
    val priorityVolumePercent: Int = 80,

    /** "Ring loudly" for an ordinary contact: one ring, no repeats. */
    val contactRingMs: Long = 8 * SECOND,
    /** Long enough to know the ringing when it is tried out in the settings. */
    val previewRingMs: Long = 3 * SECOND,

    // --- Clashes ---
    /** "Test ring": the seconds it counts down, enough to lock the phone, and how long it rings. */
    val testRingCountdown: Int = 5,
    val testRingForMs: Long = 15 * SECOND,
    /** How far back the full test log reaches. */
    val testLogKeepsMs: Long = 48 * 60 * 60 * SECOND,
    /** Older event files are deleted when the app starts. */
    val eventFilesKeptMs: Long = 14L * 24 * 60 * 60 * SECOND,
    /** iTantra was gone for longer than this although it was on: say so on Home. */
    val stoppedNoticeAfterMs: Long = 60 * SECOND,
    /** "Keep me informed": this long after a swipe, the "iTantra is on" notification is back. */
    val statusBackMs: Long = 2 * MINUTE,
    /** After the finger lets go of "hold to talk", for the end of the last word. */
    val holdTailMs: Long = 250,
    /** While the user dictates, only a first responder alarm may break in, and only after this. */
    val dictationHoldMs: Long = 20 * SECOND,

    // --- The incoming list ---
    /** Finished entries are cleared once the list is longer than this. Open ones never are. */
    val sosListKeep: Int = 200,
    /** Past this many open SOS, the oldest one that nobody has answered and that has fallen silent is shown as lost. */
    val sosListMaxOpen: Int = 2_000,
    /** An SOS whose phone has not been heard for this long is shown as lost instead of open. */
    val sosUnheardLostMs: Long = 24 * 60 * MINUTE,
    /** ...or already after this long, when the list is full. */
    val sosSilentMs: Long = 2 * MINUTE,
    /** What a Bluetooth signal alone says about a helper may ring again only this often per SOS. Signals can be faked. */
    val signalRingGapMs: Long = 5 * MINUTE,
    /** A helper who has arrived counts as busy until the other phone has been silent for this long. */
    val helpingSilentMs: Long = 30 * MINUTE,
    /** New SOS taken in per minute, over all phones together. Restarting the sender changes nothing. */
    val sosNewPerMinute: Int = 120,
    val sosChatPerMinute: Int = 60,
    /** Per connection. More than any real phone sends. */
    val sosFramesPerMinute: Int = 240,
    val sosSyncsPerMinute: Int = 12,
    val sosWordsPerMinute: Int = 30,

    // --- Connections and signal in a crowd ---
    val maxLinks: Int = 6,
    /** Places never used for messages, so an SOS always gets through. */
    val linksKeptFree: Int = 1,
    val linksForSosNearby: Int = 4,
    /** Long enough to hand over an SOS. After this the place may go to the next phone. */
    val sosVisitMs: Long = 5 * SECOND,
    /** A new connection may turn out to be the helper who is coming, so for this long it can say who it is. Between two real phones it took 0.5 s at most. */
    val helloMs: Long = 2 * SECOND,
    val shortVisitMs: Long = 10 * SECOND,
    /** A phone that connected and said nothing is not waited for again for this long. */
    val silentCallerMs: Long = 1 * MINUTE,
    /** With this many of them, nobody can connect to this phone while it calls a helper for its own SOS... */
    val silentCallersMany: Int = 4,
    /** ...for this long at most, and after that they can again for a moment. */
    val doorClosedMs: Long = 8 * SECOND,
    val doorOpenMs: Long = 4 * SECOND,
    /** Android refused a connection for want of room: after this long one more is tried again. */
    val roomForgottenMs: Long = 2 * MINUTE,
    /** With more phones than this around, a refusal most likely means that the other one is full. */
    val roomUnknownAbove: Int = 15,
    /** The same with an own SOS and only one place: one phone after the other would take far too long. */
    val roomForgottenSosMs: Long = 5 * SECOND,
    /** Before a phone is called again that could not be reached, or whose connection broke soon. */
    val connectPausesMs: List<Long> = listOf(2 * SECOND, 5 * SECOND, 15 * SECOND, 30 * SECOND, 1 * MINUTE, 2 * MINUTE),
    val connectPauseSosMs: Long = 3 * SECOND,
    /** A connection that broke, but held at least this long, is made again at once. */
    val steadyLinkMs: Long = 1 * MINUTE,
    /** Before this phone tries again to become visible, or to let others connect, after Android refused. */
    val startPausesMs: List<Long> = listOf(3 * SECOND, 6 * SECOND, 12 * SECOND, 30 * SECOND),
    /** A search that has heard no phone at all for this long is started anew. */
    val searchQuietMs: Long = 2 * MINUTE,
    /** What still arrives on an ended connection is counted, and the count is logged at most this often. */
    val latePiecesEveryMs: Long = 1 * MINUTE,

    // --- Long range, see rules/LongRange. Only while its switch is on. ---
    /** The change takes less than a second. After this long without a word from Android, it is asked what is in use. */
    val longRangeAnswerMs: Long = 4 * SECOND,
    val longRangeAgainMs: Long = 15 * SECOND,
    /** So often on one connection. Then it stays normal. */
    val longRangeAsks: Int = 3,
    /** A connection that breaks this soon after the change was asked for broke because of it. */
    val longRangeSettleMs: Long = 15 * SECOND,
    /** A phone whose connections break so often while changing is left normal for [longRangeRestMs]. */
    val longRangeBreaks: Int = 2,
    val longRangeRestMs: Long = 10 * MINUTE,
    /** The normal signal was heard this lately: the phone is reached in the normal way. */
    val normalSignalFreshMs: Long = 6 * SECOND,
    val longVisitMs: Long = 60 * SECOND,
    /** With more phones than this heard in half a minute, ordinary phones signal less often. */
    val crowdAbove: Int = 50,

    // --- Adding people ---
    /** How long a QR code can be used. A new one is drawn at half time. */
    val personCodeMs: Long = 5 * MINUTE,
    /** After a scan: "still trying" is said after this long, and it is given up when the code is too old. */
    val personSlowMs: Long = 10 * SECOND,
    val personScanMs: Long = 5 * MINUTE,
    val personReachMs: Long = 1 * MINUTE,
    /** Someone who was refused cannot ask again for this long. They are not told. */
    val personRefusedMs: Long = 24 * 60 * MINUTE,
    val personRequestsMax: Int = 20,
    /** Per device, however often it reconnects. */
    val personRequestsPerMinute: Int = 3,
    /** One connection is one phone, and a real phone asks for one person. */
    val personRequestsPerConnection: Int = 2,
    val personFramesPerMinute: Int = 30,
    /** Connections used to learn names while "People nearby" is open. */
    val personNearbyLinks: Int = 4,

    // --- Blocking ---
    /** A new SOS waits this long, unseen and unheard, for the tag that tells whether it is blocked. */
    val blockTagWaitMs: Long = 2 * SECOND,

    // --- Dictation ---
    /** A silence this long ends a piece of speech: its text appears and listening goes on. */
    val speechPauseMs: Long = 800,
    /** Shorter noises are not speech. */
    val speechStartMs: Long = 120,
    /** Sound kept from before speech was noticed, so that the first word is whole. */
    val speechLeadMs: Long = 300,
    val speechPieceMaxMs: Long = 20 * SECOND,

    /** What the microphone hears this long after the phone's own voice is still its echo. */
    val ownVoiceTailMs: Long = 300,

    // --- Live session ---
    /** A sentence older than this is shown in the live session, and not spoken. */
    val liveSpeakWithinMs: Long = 20 * SECOND,
    /** An invitation rings this long. */
    val liveInviteMs: Long = 1 * MINUTE,
    /** While calling, this many phones nearby are visited at a time until the right one is found, each for this long. */
    val partnerVisits: Int = 2,
    val partnerVisitMs: Long = 5 * SECOND,
    /** Each side says "still here" this often. */
    val liveBeatMs: Long = 20 * SECOND,
    /** Not heard for this long: the screen says "out of reach". */
    val liveSilentMs: Long = 1 * MINUTE,
    /** ...and after this long the session ends by itself. */
    val liveEndMs: Long = 10 * MINUTE,

    // --- Pass enforcement ---
    /**
     * OFF: an app without a pass is marked "App not verified" and nothing else changes. ON: no pass means no
     * chat and no carrying of messages, and an SOS from such an app shares one alarm with all others like it.
     * Turning it on is a decision about real people's phones, and only right once all of them have a pass.
     */
    val passEnforcement: Boolean = false,
    val unprovenAlarmGapMs: Long = 10 * MINUTE,
    /** Open SOS without a pass shown one by one. The rest are one line. */
    val unprovenShown: Int = 10,

    // --- Carrying other people's messages ---
    val carryBatteryLow: Int = 15,
    val carryBatteryFine: Int = 20,
    val carryStopBelowBytes: Long = 300_000_000,
    val carryDropBelowBytes: Long = 100_000_000,

    // --- The 6-digit code ---
    /** Each run gives someone in the middle one blind guess, so the number of runs is bounded. */
    val maxCodeRunsPerSos: Int = 30,
    /** ...and per helper, so that nobody uses up the next one's. */
    val maxCodeRunsPerHelper: Int = 6,
    /** After that many, one more is allowed each time this has passed. */
    val codeAgainAfterMs: Long = 1 * MINUTE,
) {
    companion object {
        private const val SECOND = 1_000L
        private const val MINUTE = 60_000L
        val DEFAULT = PlanConfig()
    }
}
