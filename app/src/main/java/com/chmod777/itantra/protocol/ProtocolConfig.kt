package com.chmod777.itantra.protocol

/**
 * Every tunable networking parameter in one place (spec §22, §39, §43, §52).
 *
 * These are starting engineering values, not universal truths. Tests construct
 * modified copies instead of editing constants in place.
 */
data class ProtocolConfig(
    // --- Protocol identity ---
    /** 2: SOS never hops, resume and code frames. Phones with another number refuse each other. */
    val protocolMajor: Int = 2,

    // --- Link / GATT (spec §7, audit #7, §5 of IMPLEMENTATION_NOTES) ---
    val maxLinkFrameBytes: Int = 32 * 1024,
    val maxFragmentsPerFrame: Int = 4096,
    val maxReassemblyBytesPerPeer: Int = 64 * 1024,
    val maxConcurrentReassembliesPerPeer: Int = 2,
    /** Since the last part came. A long message beside music or a call takes longer than this as a whole. */
    val reassemblyTimeoutMs: Long = 20_000,
    val requestedAttMtu: Int = 517,
    /**
     * One write or one setup step. Slow is not dead: beside music or a call one took 4 s. When the other phone
     * is really gone, Android says so by itself after a few seconds, or gives up after 30.
     */
    val gattOperationTimeoutMs: Long = 15_000,
    /** The same on a connection whose writes were quick so far, see rules/StepPatience. */
    val gattQuickWriteMs: Long = 5_000,
    /** Android may be busy with something else for a moment and refuse to begin a write. */
    val gattBusyMs: Long = 3_000,
    val helloTimeoutMs: Long = 15_000,
    val gattConnectTimeoutMs: Long = 12_000,
    val linkSetupTimeoutMs: Long = 20_000,
    val gattRetryBackoffMs: List<Long> = listOf(500, 1_500, 4_000),
    val maxLinks: Int = 6,
    val roleWaitMs: Long = 6_000,
    /** Two links to one peer that became READY further apart than this are not a collision: the older is stale. */
    val duplicateLinkWindowMs: Long = 10_000,
    val connectAttemptsPerPeerPerMinute: Int = 4,
    val advertisedIdRotationMs: Long = 15 * 60_000,
    val peerStaleMs: Long = 30_000,
    val minScanStartIntervalMs: Long = 6_000,
    val maxScanStartsPer30s: Int = 4,

    // --- Does the other phone still hear this one? See rules/LinkHealth. ---
    val linkTickMs: Long = 1_000,
    /** An idle connection proves this often that both directions work. */
    val linkProofEveryMs: Long = 60_000,
    /** The same while there is an SOS on it. */
    val linkProofSosMs: Long = 10_000,
    val linkCheckAfterMessageMs: Long = 10_000,
    val linkCheckAfterSosMs: Long = 3_000,
    /** For one answer. A slow connection gets more. */
    val linkAnswerMs: Long = 5_000,
    /** Long range sends eight times slower or worse, and much of it twice where it is hardly heard. */
    val linkAnswerLongRangeMs: Long = 12_000,
    val linkQuestions: Int = 2,

    // --- Noise hop security (spec §9, audit #6) ---
    /** For each message of the handshake, so a slow phone gets its time and a silent one does not. */
    val noiseHandshakeTimeoutMs: Long = 10_000,
    val noiseHandshakeAtMostMs: Long = 30_000,
    val noiseHandshakesPerPeerPerMinute: Int = 6,
    val maxMalformedFramesPerSession: Int = 3,

    // --- Private messages (spec §22, §51, audit E) ---
    val privateTextMaxBytes: Int = 16 * 1024,
    val normalPrivateCopyBudget: Int = 4,
    val urgentPrivateCopyBudget: Int = 8,
    val normalPrivateLifetimeMs: Long = 24 * 60 * 60_000L,
    val urgentPrivateLifetimeMs: Long = 6 * 60 * 60_000L,
    val privateHopGuard: Int = 16,
    /** To how many other phones one phone hands a message on. The receiver does not count, and the number does not halve on the way. */
    val handOnLimit: Int = 3,
    /** Above this share of [maxStoredBundles] or [maxStoredBytes] only the halving copy budget counts. */
    val handOnWhileUsedBelow: Double = 0.25,
    /** What lives shorter keeps to the copy budget: the signals of a live session come every few seconds. */
    val handOnMinLifetimeMs: Long = 60 * 60_000L,
    /** A phone that broke off a transfer and stays away holds up the others only this long. */
    val handOnRetryMs: Long = 60_000,
    /**
     * What is inside a message is filled up to the next of these, so that nobody can see how long a text is. The first one
     * is the largest that always goes through the air in one piece of 512 bytes: with 296, a message that is on its way for
     * more than a minute needs two, because its age takes more room. Reading only checks the last one.
     */
    val paddingBucketsBytes: List<Int> = listOf(295, 512, 1024, 4096, 16 * 1024, 24 * 1024),
    val maxCiphertextBytes: Int = 24 * 1024 + 64,

    // --- DTN store / inventory (spec §24, §27, §31, §52) ---
    val inventoryPageSize: Int = 32,
    val maxInventoryPages: Int = 16,
    val maxWantsPerEncounterRound: Int = 64,
    /** Per session, per sliding minute (not lifetime caps). */
    val maxDestinationClaimsPerSession: Int = 60,
    val maxBytesAcceptedPerSession: Long = 2L * 1024 * 1024,
    val maxBundlesAcceptedPerSession: Int = 64,
    val maxStoredBundles: Int = 512,
    val maxStoredBytes: Long = 8L * 1024 * 1024,
    val maxStoredBytesPerPeerSession: Long = 1L * 1024 * 1024,
    val seenGraceMs: Long = 60 * 60_000L,
    val agePersistIntervalMs: Long = 60_000,
    val expirySweepIntervalMs: Long = 30_000,
    val pendingSplitTimeoutMs: Long = 10 * 60_000L,
    val minInventoryRoundIntervalMs: Long = 5_000,
    /** The same while the user is in a live session, where every second counts. */
    val liveRoundIntervalMs: Long = 1_000,
    /** Twice what an honest phone sends: lists that were held up can arrive together. */
    val maxInboundRoundsPerMinute: Int = 120,
    /** Anti-entropy: each live session re-runs inventory at least this often, so refused or missed transfers retry. */
    val periodicInventoryRoundMs: Long = 30_000,

    // --- SOS. Who is asked and when lives in rules/PlanConfig. ---
    val maxSosRequestsPerPeerPerMinute: Int = 6,
    val sosChatTextMaxBytes: Int = 2 * 1024,

    // --- Benchmark ---
    val probeTimeoutMs: Long = 15_000,
    val maxProbePayloadBytes: Int = 16 * 1024,
) {
    fun copyBudget(priority: Priority): Int = when (priority) {
        Priority.NORMAL -> normalPrivateCopyBudget
        Priority.URGENT -> urgentPrivateCopyBudget
    }

    fun lifetimeMs(priority: Priority): Long = when (priority) {
        Priority.NORMAL -> normalPrivateLifetimeMs
        Priority.URGENT -> urgentPrivateLifetimeMs
    }

    companion object {
        val DEFAULT = ProtocolConfig()
    }
}

enum class Priority(val wire: Int) {
    NORMAL(0),
    URGENT(1);

    companion object {
        fun fromWire(value: Long): Priority? = entries.firstOrNull { it.wire.toLong() == value }
    }
}
