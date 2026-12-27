// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path

/**
 * The unique key of one firing: the rule, the car session and the rule's edge sequence in that session. A key is
 * claimed in the [RunLedger] before anything runs, so it can be claimed once, whatever the process does.
 */
@Serializable
data class RunKey(val ruleId: String, val sessionId: String, val edge: Int) {
    override fun toString(): String = "$ruleId/$sessionId#$edge"
}

@Serializable
enum class RunStatus {
    /** The edge fired and the key is claimed; nothing has run yet. */
    CLAIMED,

    /** The actions have started. A process that dies here leaves the record as is; it is never re-run. */
    EXECUTING,
    EXECUTED,

    /** Some actions ran, then the run stopped (policy changed or an action failed). */
    PARTIAL,
    FAILED,

    /** The edge fired but nothing ran, for the recorded [HoldReason]. */
    HELD_BACK,

    /**
     * Every action was carried out and at least one ([ActionResult.Partial]) in a reduced form, for example an app
     * placed as a shortcut, or a pane requested but not yet observed; the record's `detail` and `actionResults` say
     * which. Not [PARTIAL], which means the run stopped part way. Added after the first ledgers were written: those
     * files load unchanged (the schema did not change), but a build older than this value cannot read a ledger that
     * contains it and reports it unreadable rather than guessing.
     */
    EXECUTED_REDUCED,
    ;

    val isFinished: Boolean
        get() = this == EXECUTED || this == PARTIAL || this == FAILED || this == HELD_BACK || this == EXECUTED_REDUCED

    /**
     * True for a run whose actions were all carried out, in full ([EXECUTED]) or with at least one in a reduced form
     * ([EXECUTED_REDUCED]). Use it to count "runs that ran"; [PARTIAL] (stopped part way) and [FAILED] are not.
     */
    val carriedOut: Boolean get() = this == EXECUTED || this == EXECUTED_REDUCED

    /**
     * True when the rule may have done something, so cooldown and once-per-trip count it. A reduced run counts: its
     * actions were carried out, in part, and are not repeated.
     */
    val counts: Boolean get() = this != HELD_BACK
}

@Serializable
enum class HoldReason {
    CONDITION_FALSE,
    CONDITION_UNKNOWN,
    COOLDOWN,
    ONCE_PER_TRIP,

    /** Immediately before acting, the driving policy no longer permitted the action. */
    POLICY_RESTRICTED,
    SESSION_ENDED,

    /** The rule was edited, paused, deleted or un-approved between the edge and the run. */
    RULE_CHANGED,

    /** A claimed run was found unfinished after a restart; it is not run again. */
    INTERRUPTED,

    /**
     * Its time of day passed while nothing watched. Added after the first ledgers were written, like
     * [RunStatus.EXECUTED_REDUCED]: a build older than this value cannot read a ledger that contains it.
     */
    MISSED,
}

@Serializable
data class RunRecord(
    val key: RunKey,
    val ruleRevision: Int,
    val claimedAtMs: Long,
    val status: RunStatus,
    /** What the edge was, in words. */
    val why: String,
    val holdReason: HoldReason? = null,
    val detail: String = "",
    val finishedAtMs: Long? = null,
    val actionResults: List<String> = emptyList(),
    /**
     * The boot [claimedAtMs] was stamped in ([BootClock.bootId]) and the wall clock then, set by the ledger at claim.
     * Null in records from before they existed; see [Cooldown] for how such a record is judged.
     */
    val bootId: String? = null,
    val wallMs: Long? = null,
)

/**
 * The ledger's history before [atMs] is unknown: the file could not be read ([detail]) and was kept aside as [keptAs]
 * (a file name next to the ledger; null if it was left in place). Every rule counts it as a run at [atMs] for its
 * cooldown, so a run the lost file held cannot be repeated inside its cooldown, and nothing is held longer than one.
 */
@Serializable
data class HistoryLoss(
    val atMs: Long,
    val detail: String,
    val keptAs: String? = null,
    val bootId: String? = null,
    val wallMs: Long? = null,
)

sealed interface ClaimResult {
    data class Claimed(val record: RunRecord) : ClaimResult

    /** The exact record, or a later edge proving that this sequence number is retired. Never run either way. */
    data class Duplicate(val existing: RunRecord) : ClaimResult

    /** The claim could not be stored, so nothing may run. */
    data class Unavailable(val message: String) : ClaimResult
}

sealed interface TransitionResult {
    data class Done(val record: RunRecord) : TransitionResult

    data object NotFound : TransitionResult

    /** The record was not in a state this transition may leave. */
    data class WrongState(val current: RunRecord) : TransitionResult

    data class Unavailable(val message: String) : TransitionResult
}

/**
 * A persistent, unique-keyed record of every firing, written *before* acting. It is the guard against a duplicate
 * execution after a process restart: a key that exists is never run again, and an unfinished record is marked
 * interrupted, never retried.
 */
interface RunLedger {
    /** Set when this ledger replaced one that could not be read; see [HistoryLoss]. */
    val historyLost: HistoryLoss? get() = null

    /** The boot and wall clock this ledger stamps claims with and judges cooldowns by ([Cooldown]). */
    val boot: BootClock get() = BootClock.UNKNOWN

    fun claim(record: RunRecord): ClaimResult

    /** CLAIMED to EXECUTING. Anything else is [TransitionResult.WrongState], which is how a second run is refused. */
    fun begin(key: RunKey): TransitionResult

    /** CLAIMED or EXECUTING to a finished status. */
    fun finish(
        key: RunKey,
        status: RunStatus,
        atMs: Long,
        holdReason: HoldReason? = null,
        detail: String = "",
        actionResults: List<String> = emptyList(),
    ): TransitionResult

    fun get(key: RunKey): RunRecord?

    /** Retained records in claim order, not an audit log. */
    fun records(): List<RunRecord>

    fun recordsFor(ruleId: String): List<RunRecord> = records().filter { it.key.ruleId == ruleId }

    /** Starts at 1. Saturate at exhaustion so the next claim is a duplicate, never a wrapped new key. */
    fun nextEdge(ruleId: String, sessionId: String): Int {
        val last = records().asSequence().map { it.key }
            .filter { it.ruleId == ruleId && it.sessionId == sessionId }.maxOfOrNull { it.edge } ?: 0
        return if (last == Int.MAX_VALUE) last else last + 1
    }

    /** Interrupts unfinished runs. An EXECUTING run may already have acted, so it counts as a failure. */
    fun interruptUnfinished(atMs: Long): Int
}

/**
 * What a ledger keeps after each change, so it does not grow without bound and no decision changes because of it.
 *
 * Sessions are sequential and unique per attach/process. Edges within a rule/session increase; the highest
 * edge retires all lower numbers, even after compaction. No new claims belong to a closed session.
 * Keep the latest record (explanation), latest finished counted run (cooldown), first finished counted run
 * this trip (once-per-trip witness), and this trip's high water mark per rule. Unfinished runs can still
 * change state, so keep them separately. Bound: [recentRuns] + 4 per rule id + unfinished, even on long trips.
 */
class RunRetention(val recentRuns: Int, val perRule: Int = 1) {
    init {
        require(recentRuns >= 0) { "recentRuns must not be negative" }
        require(perRule >= 1) { "the latest record of a rule is always kept" }
    }

    fun retain(records: List<RunRecord>): List<RunRecord> {
        if (records.size <= recentRuns) return records
        val currentSession = records.last().key.sessionId
        // A rule that fires at every light must not push out what a person wants to know about the others.
        val latest = HashMap<String, ArrayDeque<Int>>()
        val latestCounted = HashMap<String, Int>()
        val firstThisTrip = HashMap<String, Int>()
        val highest = HashMap<String, Int>()
        records.forEachIndexed { i, r ->
            val rule = r.key.ruleId
            latest.getOrPut(rule) { ArrayDeque() }.apply {
                addLast(i)
                if (size > perRule) removeFirst()
            }
            val counted = r.status.counts && r.status.isFinished
            if (counted) latestCounted[rule] = i
            if (r.key.sessionId == currentSession) {
                if (counted) firstThisTrip.putIfAbsent(rule, i)
                val previous = highest[rule]
                if (previous == null || records[previous].key.edge < r.key.edge) highest[rule] = i
            }
        }
        val keep = latest.values.flatMapTo(HashSet()) { it }
        keep.addAll(latestCounted.values)
        keep.addAll(firstThisTrip.values)
        keep.addAll(highest.values)
        val recentFrom = records.size - recentRuns
        return records.filterIndexed { i, r ->
            i >= recentFrom || i in keep || !r.status.isFinished
        }
    }

    companion object {
        val DEFAULT: RunRetention = RunRetention(recentRuns = 50, perRule = 5)

        /** Keeps everything (the behaviour before retention; for comparisons in tests). */
        val KEEP_ALL: RunRetention = RunRetention(Int.MAX_VALUE)
    }
}

/** The shared logic; subclasses decide whether and how the list is stored. */
abstract class BaseRunLedger(
    initial: List<RunRecord>,
    final override val historyLost: HistoryLoss? = null,
    private val retention: RunRetention = RunRetention.DEFAULT,
    final override val boot: BootClock = BootClock.UNKNOWN,
) : RunLedger {
    private companion object {
        const val MAX_RETAINED = 1_024
    }

    private val lock = Any()
    private var all: List<RunRecord> = retention.retain(initial)
    private var interruptionFailure: String? = null

    /** Stores [records]; throws [IOException] if it cannot, in which case the change is not applied. */
    protected abstract fun persist(records: List<RunRecord>)

    override fun claim(record: RunRecord): ClaimResult = synchronized(lock) {
        interruptionFailure?.let { return ClaimResult.Unavailable(it) }
        val key = record.key
        if (key.edge <= 0) return ClaimResult.Unavailable("invalid edge number")
        all.firstOrNull { it.key == key }?.let { return ClaimResult.Duplicate(it) }
        all.lastOrNull {
            it.key.ruleId == key.ruleId && it.key.sessionId == key.sessionId && it.key.edge > key.edge
        }?.let { return ClaimResult.Duplicate(it) }
        val claimed = record.copy(
            status = RunStatus.CLAIMED,
            holdReason = null,
            finishedAtMs = null,
            bootId = record.bootId ?: boot.bootId,
            wallMs = record.wallMs ?: boot.wallMs(),
        )
        val next = retention.retain(all + claimed)
        // Never evict decision state to admit another rule or an unbounded backlog of pending actions.
        if (retention !== RunRetention.KEEP_ALL && next.size > MAX_RETAINED) {
            return ClaimResult.Unavailable("run ledger capacity reached")
        }
        try {
            persist(next)
        } catch (e: IOException) {
            return ClaimResult.Unavailable(e.message ?: "ledger not writable")
        }
        all = next
        ClaimResult.Claimed(claimed)
    }

    override fun begin(key: RunKey): TransitionResult =
        transition(key, setOf(RunStatus.CLAIMED)) { it.copy(status = RunStatus.EXECUTING) }

    override fun finish(
        key: RunKey,
        status: RunStatus,
        atMs: Long,
        holdReason: HoldReason?,
        detail: String,
        actionResults: List<String>,
    ): TransitionResult {
        require(status.isFinished) { "$status is not a finished status" }
        return transition(key, setOf(RunStatus.CLAIMED, RunStatus.EXECUTING)) {
            it.copy(
                status = status,
                holdReason = holdReason,
                detail = detail,
                finishedAtMs = atMs,
                actionResults = actionResults
            )
        }
    }

    override fun get(key: RunKey): RunRecord? = synchronized(lock) { all.firstOrNull { it.key == key } }

    override fun records(): List<RunRecord> = synchronized(lock) { all }

    override fun interruptUnfinished(atMs: Long): Int = synchronized(lock) {
        val unfinished = all.count { !it.status.isFinished }
        if (unfinished == 0) return 0
        val next = retention.retain(all.map {
            if (it.status.isFinished) it
            else it.copy(
                status = if (it.status == RunStatus.EXECUTING) RunStatus.FAILED else RunStatus.HELD_BACK,
                holdReason = HoldReason.INTERRUPTED,
                detail = "The app restarted while it was running. It won't run again.",
                finishedAtMs = atMs,
            )
        })
        try {
            persist(next)
        } catch (e: IOException) {
            // A stale PendingRun must not be able to begin if the next write happens to work.
            interruptionFailure = e.message ?: "could not interrupt unfinished runs"
            return 0
        }
        interruptionFailure = null
        all = next
        unfinished
    }

    private fun transition(key: RunKey, from: Set<RunStatus>, change: (RunRecord) -> RunRecord): TransitionResult =
        synchronized(lock) {
            interruptionFailure?.let { return TransitionResult.Unavailable(it) }
            val index = all.indexOfFirst { it.key == key }
            if (index < 0) return TransitionResult.NotFound
            val current = all[index]
            if (current.status !in from) return TransitionResult.WrongState(current)
            val updated = change(current)
            val next = retention.retain(all.toMutableList().also { it[index] = updated })
            try {
                persist(next)
            } catch (e: IOException) {
                return TransitionResult.Unavailable(e.message ?: "ledger not writable")
            }
            all = next
            TransitionResult.Done(updated)
        }
}

/** A ledger that lives and dies with the process. For tests, replays and dry runs. */
class InMemoryRunLedger private constructor(
    initial: List<RunRecord>,
    historyLost: HistoryLoss?,
    retention: RunRetention,
    boot: BootClock,
    private val readOnly: Boolean,
) : BaseRunLedger(initial, historyLost, retention, boot) {
    constructor(
        initial: List<RunRecord> = emptyList(),
        historyLost: HistoryLoss? = null,
        retention: RunRetention = RunRetention.DEFAULT,
        boot: BootClock = BootClock.UNKNOWN,
    ) : this(initial, historyLost, retention, boot, false)

    override fun persist(records: List<RunRecord>) {
        if (readOnly) throw UnreadableStoreException("run ledger unavailable; reopen after restoring storage")
    }

    internal companion object {
        fun unavailable(loss: HistoryLoss, boot: BootClock) =
            InMemoryRunLedger(emptyList(), loss, RunRetention.DEFAULT, boot, true)
    }
}

@Serializable
private class LedgerFile(val schemaVersion: Int, val records: List<RunRecord>, val historyLost: HistoryLoss? = null)

/** What opening a file-backed ledger gave. */
sealed interface LedgerOpen {
    val ledger: RunLedger

    /**
     * [migrationPending]: records from before boot ids were given one ([FileRunLedger.open]) but it could not be
     * stored yet (why, in the system's words); the ledger's next write stores it.
     */
    data class Opened(override val ledger: FileRunLedger, val migrationPending: String? = null) : LedgerOpen

    /**
     * The file could not be read or decoded ([problem]); it is never deleted. Its bytes were kept as [keptAs] and the
     * file replaced by an empty ledger; or, if that was not possible ([keptAs] null), the file is left where it is and
     * [ledger] is read-only until reopened. Either way [RunLedger.historyLost] is set.
     */
    data class Recovered(override val ledger: RunLedger, val problem: String, val keptAs: Path?) : LedgerOpen
}

/**
 * A ledger stored as one JSON file, `{"schemaVersion":1,"records":[...]}`, through [StoreFiles]. Every change is written
 * to a temporary file next to it, forced to storage and renamed over the original ([replace]), so a crash leaves either
 * the old file or the new one. The whole (bounded, see [RunRetention]) file is written each time; a file from before
 * retention is compacted on load and rewritten on migration or the first change.
 */
class FileRunLedger private constructor(
    private val path: Path,
    private val files: StoreFiles,
    initial: List<RunRecord>,
    historyLost: HistoryLoss?,
    retention: RunRetention,
    boot: BootClock,
) : BaseRunLedger(initial, historyLost, retention, boot) {

    override fun persist(records: List<RunRecord>) {
        val bytes = encode(records, historyLost)
        if (bytes.size > MAX_BYTES) throw IOException("run ledger exceeds $MAX_BYTES bytes")
        files.replace(path, bytes)
    }

    companion object {
        const val SCHEMA_VERSION: Int = 1
        private const val MAX_BYTES = 8 * 1024 * 1024
        private val JSON = Json { encodeDefaults = true; prettyPrint = true }

        private fun encode(records: List<RunRecord>, lost: HistoryLoss?): ByteArray =
            JSON.encodeToString(LedgerFile.serializer(), LedgerFile(SCHEMA_VERSION, records, lost))
                .toByteArray(Charsets.UTF_8)

        /**
         * Opens [path], creating an empty ledger if the file does not exist. A file that cannot be read or decoded is
         * never deleted and never guessed at: see [LedgerOpen.Recovered]. [clock] and [boot] stamp the [HistoryLoss].
         *
         * Adopt a missing id when possible. With an uptime origin and either id missing, a future stamp proves an
         * earlier timeline ([BootClock.EARLIER_BOOT]); persist that fact before uptime passes the old stamp.
         */
        fun open(
            path: Path,
            clock: VehicleClock,
            files: StoreFiles = StoreFiles.SYSTEM,
            retention: RunRetention = RunRetention.DEFAULT,
            boot: BootClock = BootClock.UNKNOWN,
        ): LedgerOpen {
            val bytes = try {
                if (!files.exists(path)) {
                    return LedgerOpen.Opened(FileRunLedger(path, files, emptyList(), null, retention, boot))
                }
                files.readLedger(path, MAX_BYTES)
            } catch (e: IOException) {
                val problem = "it cannot be read: ${e.message ?: e::class.java.simpleName}"
                return recover(path, clock, files, retention, boot, problem, null)
            }
            // Decode once, without building a second JSON tree for large legacy ledgers. Never put excerpts
            // from a malformed file in the replacement ledger or the user-visible failure message.
            val decoded = try {
                JSON.decodeFromString(LedgerFile.serializer(), bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (e: java.nio.charset.CharacterCodingException) {
                return recover(path, clock, files, retention, boot, "it is malformed: invalid UTF-8", bytes)
            } catch (e: IllegalArgumentException) {
                return recover(path, clock, files, retention, boot, "it is malformed: invalid ledger data", bytes)
            }
            if (decoded.schemaVersion != SCHEMA_VERSION) {
                val problem = "schema version ${decoded.schemaVersion} is not supported (expected $SCHEMA_VERSION)"
                return recover(path, clock, files, retention, boot, problem, bytes)
            }
            val keys = HashSet<RunKey>()
            if (decoded.records.any { it.key.edge <= 0 || !keys.add(it.key) }) {
                return recover(path, clock, files, retention, boot, "it is malformed: invalid or duplicate edge", bytes)
            }
            val now = clock.nowMs()
            val retained = retention.retain(decoded.records)
            val records = retained.map { r ->
                val id = adopted(r.bootId, r.claimedAtMs, now, boot)
                if (id == r.bootId) r else r.copy(bootId = id)
            }
            val lost = decoded.historyLost?.let { it.copy(bootId = adopted(it.bootId, it.atMs, now, boot)) }
            val ledger = FileRunLedger(path, files, records, lost, retention, boot)
            if (records != retained || lost != decoded.historyLost) {
                // Pin the timeline before uptime can catch an old stamp. If this fails the next claim
                // must store the adoption along with the claim before anything may run.
                try {
                    ledger.persist(records)
                } catch (e: IOException) {
                    return LedgerOpen.Opened(ledger, migrationPending = e.message ?: "not writable")
                }
            }
            return LedgerOpen.Opened(ledger)
        }

        private fun adopted(id: String?, atMs: Long, nowMs: Long, boot: BootClock): String? = when {
            id != null && boot.bootId != null -> id
            atMs <= nowMs -> id ?: boot.bootId
            boot.bootStartMs != null -> BootClock.EARLIER_BOOT
            else -> id
        }

        private fun recover(
            path: Path,
            clock: VehicleClock,
            files: StoreFiles,
            retention: RunRetention,
            boot: BootClock,
            problem: String,
            bytes: ByteArray?,
        ): LedgerOpen {
            var detail = problem
            if (bytes != null) {
                try {
                    val kept = files.keepCopy(path, bytes)
                    val lost = HistoryLoss(clock.nowMs(), problem, kept.fileName.toString(), boot.bootId, boot.wallMs())
                    files.replace(path, encode(emptyList(), lost))
                    return LedgerOpen.Recovered(
                        FileRunLedger(path, files, emptyList(), lost, retention, boot),
                        problem,
                        kept
                    )
                } catch (e: IOException) {
                    // The unusable file stays where it is and is found again at the next start.
                    detail = "$problem; it could not be set aside: ${e.message ?: e::class.java.simpleName}"
                }
            }
            val lost = HistoryLoss(clock.nowMs(), detail, keptAs = null, bootId = boot.bootId, wallMs = boot.wallMs())
            val memory = InMemoryRunLedger.unavailable(lost, boot)
            return LedgerOpen.Recovered(memory, detail, keptAs = null)
        }
    }
}
