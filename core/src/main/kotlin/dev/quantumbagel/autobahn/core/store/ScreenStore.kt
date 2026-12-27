// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.store

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import dev.quantumbagel.autobahn.core.screen.ScreenNames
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

/**
 * Everything a store holds: the saved revisions, oldest first (the last is the head), and the named screens.
 *
 * @param revisionFloor the highest revision number ever handed out, saved or not, as far as the store was told (see
 *   [ScreenStore.reserveRevisions]); an editor opened on this state numbers new content above it, so a number that
 *   once identified an unsaved screen never identifies a different one after a restart. 0 when nothing was reserved.
 */
data class StoreState(val history: List<HistoryEntry>, val named: List<NamedScreen>, val revisionFloor: Long = 0) {
    init {
        require(history.isNotEmpty()) { "a store always has a head revision" }
    }

    val head: HistoryEntry get() = history.last()

    fun entry(revision: Long): HistoryEntry? = history.lastOrNull { it.revision == revision }

    fun named(name: String): NamedScreen? = named.firstOrNull { ScreenNames.same(it.name, name) }

    /** Whether Undo can step back from the head: steps left and the target still retained. */
    val undoAvailable: Boolean get() = head.undoSteps > 0 && head.undoTarget?.let { entry(it) } != null
}

/** A named screen's new name. */
data class NamedRename(val from: String, val to: String)

/**
 * One atomic change: a new head revision written only if the head is still [expectedHead], optionally with a named
 * screen saved alongside it, then optionally one renamed and one deleted (applied in that order, all or nothing).
 */
data class StoreTransaction(
    val expectedHead: Long,
    val entry: HistoryEntry,
    val named: NamedScreen? = null,
    val renamed: NamedRename? = null,
    val deleted: String? = null,
)

sealed interface CommitResult {
    data class Committed(val state: StoreState) : CommitResult

    /** The head moved since the caller read it; nothing was written. */
    data class Conflict(val headRevision: Long) : CommitResult

    /** Nothing was written (I/O or a broken rule); the previous state stands. */
    data class Failed(val reason: String) : CommitResult
}

/**
 * Persistence for the saved screen, its history and the named screens. A commit is all-or-nothing and only applies on
 * top of the head it was computed against. Temporary (unsaved) changes never reach a store.
 */
interface ScreenStore {
    fun read(): StoreState

    fun commit(transaction: StoreTransaction): CommitResult

    /**
     * Records that revision numbers up to [upTo] may have been handed out for content that is not saved (temporary
     * changes), so that after a restart [StoreState.revisionFloor] keeps them from being issued again for different
     * content. Never lowers the floor. Returns false when it could not be recorded. A store that cannot persist this
     * keeps the default (nothing recorded, true) and loses only that protection.
     */
    fun reserveRevisions(upTo: Long): Boolean = true

    /**
     * Replaces the saved layouts and nothing else: no new revision, and Undo is as it was. For a second screen that shares
     * them ([SharedNamesStore]). False when nothing was written; a store that cannot do it keeps the default.
     */
    fun putNamed(named: List<NamedScreen>): Boolean = false
}

/**
 * The store of one more display: its own screen, history and Undo in [own], and the saved layouts of [shared], which every
 * display has in common. The two are written one after the other. If the second write fails the first is taken back, and
 * a crash between them leaves a saved layout that this display is not marked as showing, never a lost one.
 */
class SharedNamesStore(private val own: ScreenStore, private val shared: ScreenStore) : ScreenStore {
    override fun read(): StoreState = own.read().copy(named = shared.read().named)

    override fun commit(transaction: StoreTransaction): CommitResult {
        val planned = StoreRules.apply(read(), transaction)
        if (planned !is CommitResult.Committed) return planned
        val before = shared.read().named
        val after = planned.state.named
        if (after != before && !shared.putNamed(after)) return CommitResult.Failed("could not write the saved layouts")
        val result = own.commit(transaction.copy(named = null, renamed = null, deleted = null))
        if (result is CommitResult.Committed) return CommitResult.Committed(read())
        if (after != before) shared.putNamed(before)
        return result
    }

    override fun reserveRevisions(upTo: Long): Boolean = own.reserveRevisions(upTo)

    override fun putNamed(named: List<NamedScreen>): Boolean = shared.putNamed(named)
}

/** The revision rules every store shares, so the in-memory and file stores cannot disagree. */
object StoreRules {
    /** Saved revisions kept; Undo can never reach further back than this. */
    const val HISTORY_LIMIT: Int = 50

    /** Consecutive Undos available from any revision. */
    const val UNDO_DEPTH: Int = 20

    fun initial(document: ScreenDocument, clock: Clock): StoreState =
        StoreState(listOf(HistoryEntry(document, Origin.DEFAULT, null, null, null, 0, clock.nowMillis())), emptyList())

    fun apply(state: StoreState, transaction: StoreTransaction): CommitResult {
        if (transaction.expectedHead != state.head.revision) return CommitResult.Conflict(state.head.revision)
        if (transaction.entry.revision <= state.head.revision) {
            return CommitResult.Failed("revision ${transaction.entry.revision} is not newer than the head ${state.head.revision}")
        }
        var named = state.named
        transaction.named?.let { screen ->
            if (ScreenNames.normalize(screen.name) != screen.name) return CommitResult.Failed("'${screen.name}' is not a valid screen name")
            val existing = named.indexOfFirst { ScreenNames.same(it.name, screen.name) }
            named = if (existing >= 0) {
                named.toMutableList().also { it[existing] = screen }
            } else {
                if (named.size >= ScreenLimits.MAX_NAMED_SCREENS) {
                    return CommitResult.Failed("at most ${ScreenLimits.MAX_NAMED_SCREENS} named screens can be saved")
                }
                named + screen
            }
        }
        transaction.renamed?.let { r ->
            val at = named.indexOfFirst { ScreenNames.same(it.name, r.from) }
            if (at < 0) return CommitResult.Failed("there is no saved screen called '${r.from}'")
            val to = ScreenNames.normalize(r.to) ?: return CommitResult.Failed("'${r.to}' is not a valid screen name")
            if (named.withIndex().any { (i, n) -> i != at && ScreenNames.same(n.name, to) }) {
                return CommitResult.Failed("a screen called '$to' already exists")
            }
            named = named.toMutableList().also { it[at] = it[at].copy(name = to) }
        }
        transaction.deleted?.let { name ->
            if (named.none { ScreenNames.same(it.name, name) }) {
                return CommitResult.Failed("there is no saved screen called '$name'")
            }
            named = named.filterNot { ScreenNames.same(it.name, name) }
        }
        return CommitResult.Committed(
            StoreState((state.history + transaction.entry).takeLast(HISTORY_LIMIT), named, state.revisionFloor),
        )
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

    override fun reserveRevisions(upTo: Long): Boolean {
        if (upTo > state.revisionFloor) state = state.copy(revisionFloor = upTo)
        return true
    }

    override fun putNamed(named: List<NamedScreen>): Boolean {
        state = state.copy(named = named)
        return true
    }
}
