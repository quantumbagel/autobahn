// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Why a revision exists. */
@Serializable
enum class Origin {
    @SerialName("default")
    DEFAULT,

    @SerialName("edit")
    EDIT,

    @SerialName("undo")
    UNDO,

    @SerialName("restore")
    RESTORE,
}

/**
 * One saved revision. [undoTarget] is the revision Undo restores from here and [undoSteps] how many consecutive Undos
 * remain available (capped at [StoreRules.UNDO_DEPTH]); [requestId] lets a repeated request find its recorded result
 * after a restart instead of executing again.
 */
data class HistoryEntry(
    val document: ScreenDocument,
    val origin: Origin,
    val source: String?,
    val requestId: String?,
    val undoTarget: Long?,
    val undoSteps: Int,
    val createdAtMillis: Long,
) {
    val revision: Long get() = document.revision
}

/** Everything a store holds: the saved revisions, oldest first (the last is the head). */
data class StoreState(val history: List<HistoryEntry>) {
    init {
        require(history.isNotEmpty()) { "a store always has a head revision" }
    }

    val head: HistoryEntry get() = history.last()

    fun entry(revision: Long): HistoryEntry? = history.lastOrNull { it.revision == revision }

    /** Whether Undo can step back from the head: steps left and the target still retained. */
    val undoAvailable: Boolean get() = head.undoSteps > 0 && head.undoTarget?.let { entry(it) } != null
}

/** One atomic change: a new head revision written only if the head is still [expectedHead]. */
data class StoreTransaction(val expectedHead: Long, val entry: HistoryEntry)

sealed interface CommitResult {
    data class Committed(val state: StoreState) : CommitResult

    /** The head moved since the caller read it; nothing was written. */
    data class Conflict(val headRevision: Long) : CommitResult

    /** Nothing was written (I/O or a broken rule); the previous state stands. */
    data class Failed(val reason: String) : CommitResult
}

/**
 * Persistence for the saved screen and its history. A commit is all-or-nothing and only applies on
 * top of the head it was computed against.
 */
interface ScreenStore {
    fun read(): StoreState

    fun commit(transaction: StoreTransaction): CommitResult
}

/** The revision rules every store shares, so the in-memory and file stores cannot disagree. */
object StoreRules {
    /** Saved revisions kept; Undo can never reach further back than this. */
    const val HISTORY_LIMIT: Int = 50

    /** Consecutive Undos available from any revision. */
    const val UNDO_DEPTH: Int = 20

    fun initial(document: ScreenDocument, clock: Clock): StoreState =
        StoreState(listOf(HistoryEntry(document, Origin.DEFAULT, null, null, null, 0, clock.nowMillis())))

    fun apply(state: StoreState, transaction: StoreTransaction): CommitResult {
        if (transaction.expectedHead != state.head.revision) return CommitResult.Conflict(state.head.revision)
        if (transaction.entry.revision <= state.head.revision) {
            return CommitResult.Failed("revision ${transaction.entry.revision} is not newer than the head ${state.head.revision}")
        }
        return CommitResult.Committed(StoreState((state.history + transaction.entry).takeLast(HISTORY_LIMIT)))
    }
}

/** A store in memory, for tests and for running with storage unavailable. */
class InMemoryScreenStore(initial: StoreState) : ScreenStore {
    constructor(document: ScreenDocument, clock: Clock) : this(StoreRules.initial(document, clock))

    private var state: StoreState = initial

    /** Commits that changed the state, so tests can prove an edit ran exactly once. */
    var commits: Int = 0
        private set

    override fun read(): StoreState = state

    override fun commit(transaction: StoreTransaction): CommitResult {
        val result = StoreRules.apply(state, transaction)
        if (result is CommitResult.Committed) {
            state = result.state
            commits++
        }
        return result
    }
}
