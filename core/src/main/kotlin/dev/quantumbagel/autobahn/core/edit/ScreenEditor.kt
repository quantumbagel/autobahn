// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ScreenProblem
import dev.quantumbagel.autobahn.core.screen.SetShelf
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.store.CommitResult
import dev.quantumbagel.autobahn.core.store.HistoryEntry
import dev.quantumbagel.autobahn.core.store.NamedRename
import dev.quantumbagel.autobahn.core.store.Origin
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.store.StoreRules
import dev.quantumbagel.autobahn.core.store.StoreState
import dev.quantumbagel.autobahn.core.store.StoreTransaction
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The live screen (what is shown, temporary changes included) and the saved screen (what survives a restart) at one
 * moment. [hasUnsavedChanges] is true while the live screen is a temporary one; after a Save the two documents are equal
 * and it is false again.
 */
data class ScreenSnapshot(val live: ScreenDocument, val saved: ScreenDocument, val hasUnsavedChanges: Boolean)

/**
 * The one path every screen change takes, whatever its source. Stages, in order:
 *
 * 1. **plan** the operation against the live document (unknown panes or names are rejected at [Stage.REQUEST], or at
 *    [Stage.REVISION] when the base revision is stale, since the caller was looking at another screen);
 * 2. **capability**: every content the edit introduces must be supported by [capability] (and tiles must exist), except
 *    an app in a layout that is brought back whole ([EditOp.keepsMissingApps]), which keeps its window;
 * 3. **driving**: [driving] decides from the edit's [EditKind] and new apps;
 * 4. **fit**: document rules and fit on every display in [fitProfiles]; only problems the live screen does not already
 *    have reject the edit, so a screen that stopped fitting (a smaller car) can still be repaired step by step. While a
 *    window is minimized the screen is judged with it back in its place too, so restoring it always fits;
 * 5. **revision**: the request's base revision must be the live revision;
 * 6. **execution**: one store transaction (or, for a temporary change, the in-memory live screen);
 * 7. **observed outcome**: the host reports each affected pane through [report]; [outcome] resolves to all-appeared
 *    or pane-failed with Retry and Restore.
 *
 * A request id that has completed returns its recorded result and is not executed again while it is remembered (an id
 * older than both windows below is a new request). **Memory across a restart,
 * precisely:** a *committed* request id is remembered for as long as its revision is in the retained history
 * ([StoreRules.HISTORY_LIMIT]); a request that was *rejected* is not remembered at all, and nor is a committed
 * *temporary* change (it never reached the store). That is safe because a rejected request changed nothing: replaying
 * it after a restart is simply judged afresh against the screen and the car as they are then (its base revision may be
 * stale, in which case it is rejected as stale). While the editor lives, both kinds are remembered for the last
 * [MEMORY_LIMIT] ids.
 *
 * **Undo**: discards unsaved temporary changes if there are any; otherwise writes a new revision with the content the
 * head's undo target had. Up to [StoreRules.UNDO_DEPTH] consecutive Undos walk back through earlier saved states
 * (bounded by the [StoreRules.HISTORY_LIMIT] retained revisions). Undo of an Undo steps further back; it is not Redo.
 * To reverse an Undo, use [EditOp.RestoreRevision] with the result's [EditResult.Committed.previousRevision].
 *
 * **Revisions**: every content gets a new number, temporary ones included. Discarding temporary changes returns the
 * live screen to the saved revision's number, which identifies the same content. Numbers handed out to temporary
 * changes are reserved in the store ([ScreenStore.reserveRevisions], in blocks of [REVISION_RESERVE_BLOCK]) before they
 * are used, so after a restart a number that once named an unsaved screen is never given to a different one: a request
 * prepared against the lost screen (by a queued automation, a remote view) is rejected as stale instead of being
 * applied to unrelated content. The cost is a gap in the numbers after a restart that lost unsaved changes.
 *
 * **Observing change**: [snapshots], [liveDocument] and [savedDocument] are `StateFlow`s with a current value, so a host
 * (the renderer, a car presentation) can follow the screen instead of republishing it by hand after every edit. Each
 * edit that succeeds (committed, temporary, saved, undone, restored, renamed, deleted, whoever made it) is published once,
 * after it is fully applied and its outcome is being tracked; an edit that is refused publishes nothing, except that a
 * save that lost a race with another writer refreshes the saved screen and publishes that. See [snapshots] for what is
 * atomic.
 *
 * Not thread-safe: call from one thread (the flows may be collected from any).
 */
class ScreenEditor(
    private val store: ScreenStore,
    private val registry: TileRegistry,
    private val clock: Clock,
    private val activeProfile: () -> DisplayProfile,
    private val driving: DrivingCheck,
    private val capability: CapabilityCheck = CapabilityCheck.OWN_CONTENT_ONLY,
    private val fitProfiles: () -> List<DisplayProfile> = { listOf(activeProfile()) },
    compat: CompatProfiles = CompatProfiles.builtIn(),
    private val defaults: () -> ScreenDocument = { DefaultScreens.empty() },
    /**
     * The theme this screen has, when it is not its own: a car's display looks like the phone ([DisplayScreens]). No edit
     * here changes it, Undo included. Null: this screen has its own.
     */
    private val look: (() -> ThemeRef)? = null,
) {
    /**
     * Set by [DisplayScreens], so that the other displays follow whoever submitted the edit: told of each edit carried out
     * here, with the saved names as they were before it. Not of a replayed request.
     */
    internal var committed: ((op: EditOp, namesBefore: List<String>) -> Unit)? = null
    private val solver = LayoutSolver(compat)
    private val fit = FitValidator(registry, solver)
    private val planner = EditPlanner(solver, fit)

    private var state: StoreState = store.read()
    private var temp: ScreenDocument? = null
    private var highestRevision: Long = maxOf(state.head.revision, state.revisionFloor)
    private var reservedUpTo: Long = state.revisionFloor
    private val completed = LinkedHashMap<String, EditResult>()
    private val tracked = LinkedHashMap<String, Tracked>()
    private val recentLive = LinkedHashMap<Long, ScreenDocument>()

    private val _snapshots = MutableStateFlow(ScreenSnapshot(live, saved, hasUnsavedChanges = false))
    private val _liveDocument = MutableStateFlow(live)
    private val _savedDocument = MutableStateFlow(saved)

    /**
     * The live and the saved screen together, as of the last published change. Both are replaced in one step, so a
     * collector never sees the new saved screen next to the old live one (Save, Undo of unsaved changes, a rename with
     * unsaved changes pending). Equal values are not re-published, but every successful edit changes this one.
     */
    val snapshots: StateFlow<ScreenSnapshot> = _snapshots.asStateFlow()

    /**
     * What is on screen now (see [live]), as a flow with a current value. Emits when the live screen changes: a committed or
     * temporary edit, an Undo, a Restore, a rename. Not when the live screen stays the same: Save writes what is already
     * on screen. Updated in the same step as [snapshots].
     */
    val liveDocument: StateFlow<ScreenDocument> = _liveDocument.asStateFlow()

    /** False on a display whose theme is another's: it is no part of this screen, and no edit here changes it. */
    val ownsTheme: Boolean get() = look == null

    /** What survives a restart (see [saved]), as a flow with a current value. Emits when a save, Undo, Restore or rename writes. */
    val savedDocument: StateFlow<ScreenDocument> = _savedDocument.asStateFlow()

    private fun publishScreens() {
        val snapshot = ScreenSnapshot(live, saved, hasUnsavedChanges)
        _snapshots.value = snapshot
        _liveDocument.value = snapshot.live
        _savedDocument.value = snapshot.saved
    }

    private class Tracked(
        val requestId: String,
        var affected: Set<PaneId>,
        val previousRevision: Long,
        var startedAt: Long,
        val pending: MutableSet<PaneId>,
        /** What each affected pane must show for a report about it to still mean something. */
        val expected: Map<PaneId, PaneContent?>,
        val failures: MutableMap<PaneId, String> = linkedMapOf(),
    ) {
        val flow = MutableStateFlow<EditOutcome>(EditOutcome.Pending(requestId, pending.toSet()))
    }

    /** What is on screen now, including temporary changes. */
    val live: ScreenDocument get() = (temp ?: state.head.document).looked()

    /** What survives a restart. */
    val saved: ScreenDocument get() = state.head.document.looked()

    private fun ScreenDocument.looked(): ScreenDocument =
        look?.invoke()?.let { copy(theme = it) } ?: this

    val hasUnsavedChanges: Boolean get() = temp != null

    val undoAvailable: Boolean get() = temp != null || state.undoAvailable

    /** The screen that [steps] Undos in a row would lead to, or null when there are not so many. Nothing changes. */
    fun undone(steps: Int): ScreenDocument? {
        var doc = live
        var target = state.head.undoTarget
        var left = state.head.undoSteps
        for (i in 1..steps) {
            if (i == 1 && temp != null) {
                doc = saved
                continue
            }
            val entry = target?.takeIf { left > 0 }?.let { state.entry(it) } ?: return null
            doc = entry.document.withoutDanglingName().looked()
            target = entry.undoTarget
            left = minOf(left - 1, entry.undoSteps)
        }
        return doc
    }

    val namedScreens: List<String> get() = state.named.map { it.name }

    /** The saved screens with their layouts (every arrangement), in saved order: for export and previews. */
    val namedScreenLayouts: List<dev.quantumbagel.autobahn.core.screen.NamedScreen> get() = state.named

    /**
     * Fit problems of the live screen (for "why does this look wrong" in the UI), on the target displays or on any other
     * [displays]: a display that is not a target never blocks an edit, but a host may say that the screen is too small there.
     */
    fun liveProblems(displays: List<DisplayProfile> = fitProfiles()): List<ScreenProblem> = fit.validate(live, displays)

    /** The problems of [doc] as it is shown and, while windows are minimized, as it will be once they are restored. */
    private fun problemsOf(doc: ScreenDocument, profiles: List<DisplayProfile>): List<ScreenProblem> {
        val shown = fit.validate(doc, profiles)
        // Any of them can come back alone, and with the others still away the rest have more room, never less.
        if (doc.layout.minimized == null) return shown
        return (shown + fit.validate(doc.copy(layout = doc.layout.restored()), profiles)).distinctBy { it.key }
    }

    fun submit(request: EditRequest): EditResult {
        completed[request.requestId]?.let { return it }
        state.history.lastOrNull { it.requestId == request.requestId }?.let { entry ->
            val recorded = EditResult.Committed(
                request.requestId,
                entry.revision,
                false,
                emptySet(),
                entry.undoTarget ?: entry.revision
            )
            remember(completed, request.requestId, recorded)
            return recorded
        }
        val names = namedScreens
        val result = execute(request)
        remember(completed, request.requestId, result)
        if (result is EditResult.Committed) committed?.invoke(request.op, names)
        return result
    }

    /**
     * The observed outcome of a committed request, or null for unknown or rejected ones. Panes that a later edit has
     * replaced or closed since are no longer awaited (see [report]).
     */
    fun outcome(requestId: String): EditOutcome? {
        val t = tracked[requestId] ?: return null
        settle(t)
        return t.flow.value
    }

    /**
     * The host's report that [pane] appeared or failed for [requestId]. Reports for panes not awaited are ignored, and
     * so is a late report for a pane that a later edit has since replaced or closed (a superseded request): that pane
     * is dropped from the request instead of being counted as appeared or failed.
     */
    fun report(requestId: String, pane: PaneId, observation: PaneObservation): EditOutcome? {
        val t = tracked[requestId] ?: return null
        settle(t)
        if (pane in t.pending) {
            t.pending -= pane
            if (observation is PaneObservation.Failed) t.failures[pane] = observation.reason
            publish(t)
        }
        return t.flow.value
    }

    /** Fails every pane still awaited [OUTCOME_TIMEOUT_MILLIS] after its edit (or retry); returns changed outcomes. */
    fun expireOutcomes(): List<EditOutcome> {
        val now = clock.nowMillis()
        return tracked.values.toList().onEach { settle(it) }
            .filter { t -> t.pending.isNotEmpty() && now - t.startedAt >= OUTCOME_TIMEOUT_MILLIS }
            .map { t -> expire(t); t.flow.value }
    }

    /**
     * The outcome of [requestId] as a stream: the current one first, then each change, ending after the first that is
     * not [EditOutcome.Pending] (all appeared, or pane failed with which pane and why). Empty for unknown or rejected
     * ids. Changes are caused by [report], [retry] and [expireOutcomes] (or [awaitOutcome], which expires by itself), and
     * by a later edit replacing a pane that was still awaited. Intermediate states may be skipped for a slow collector;
     * the last one never is.
     *
     * Like every member, call this on the editor's thread; the returned flow may be collected anywhere.
     */
    fun outcomeUpdates(requestId: String): Flow<EditOutcome> {
        val t = tracked[requestId] ?: return emptyFlow()
        settle(t)
        return t.flow.transformWhile { emit(it); it is EditOutcome.Pending }
    }

    /**
     * Suspends until [requestId] is no longer pending and returns its outcome: [EditOutcome.AllAppeared], or
     * [EditOutcome.PaneFailed] with each failed pane and why. Null for unknown or rejected ids.
     *
     * If the host never reports a pane, it fails with the "did not appear" reason once the editor's own deadline
     * ([OUTCOME_TIMEOUT_MILLIS] after the edit or the last [retry], read from the injected [Clock]) has passed; the wait
     * itself is measured by the caller's coroutine context (so it is virtual time in `runTest`). [timeoutMillis] bounds
     * this call only: when it is shorter than that deadline and runs out, the still-[EditOutcome.Pending] outcome is
     * returned and nothing is failed. Cancelling the caller cancels the wait and changes nothing.
     *
     * Like [submit] and [report], call it where you call the editor (one thread or dispatcher).
     */
    suspend fun awaitOutcome(requestId: String, timeoutMillis: Long = OUTCOME_TIMEOUT_MILLIS): EditOutcome? {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        val t = tracked[requestId] ?: return null
        var budget = timeoutMillis
        while (true) {
            settle(t)
            if (t.flow.value !is EditOutcome.Pending) return t.flow.value
            val remaining = (OUTCOME_TIMEOUT_MILLIS - (clock.nowMillis() - t.startedAt)).coerceAtLeast(0)
            val startedAt = t.startedAt
            val wait = minOf(budget, remaining)
            val settled = withTimeoutOrNull(wait) { t.flow.first { it !is EditOutcome.Pending } }
            if (settled != null) return settled
            budget -= wait
            if (wait < remaining || t.startedAt != startedAt) {
                // Our own limit came first, or a retry gave the panes a new deadline.
                if (budget <= 0) return outcome(requestId)
                continue
            }
            expire(t)
            return t.flow.value
        }
    }

    private fun outcomeOf(t: Tracked): EditOutcome = when {
        t.pending.isNotEmpty() -> EditOutcome.Pending(t.requestId, t.pending.toSet())
        t.failures.isEmpty() -> EditOutcome.AllAppeared(t.requestId, t.affected)
        else -> EditOutcome.PaneFailed(
            t.requestId,
            t.failures.map { (pane, why) -> PaneFailure(pane, why) },
            t.failures.keys.map { RecoveryAction.Retry(it) } + RecoveryAction.Restore(t.previousRevision),
        )
    }

    private fun publish(t: Tracked) {
        t.flow.value = outcomeOf(t)
    }

    private fun expire(t: Tracked) {
        t.pending.forEach { t.failures[it] = "It didn't appear within ${OUTCOME_TIMEOUT_MILLIS / 1000} seconds." }
        t.pending.clear()
        publish(t)
    }

    /**
     * Stops awaiting panes whose content is no longer what this request put there: a later edit replaced, closed or
     * minimized them, or discarding unsaved changes took them away. Whatever the host says about them now belongs to another
     * request. Failures already recorded are kept.
     */
    private fun settle(t: Tracked) {
        if (t.pending.isEmpty()) return
        val superseded = t.pending
            .filter { live.layout.content(it) != t.expected[it] || live.layout.isMinimized(it) }.toSet()
        if (superseded.isEmpty()) return
        t.pending -= superseded
        t.affected = t.affected - superseded
        publish(t)
    }

    /**
     * Retry for a failed pane: awaits it again and returns the content the host should request, or null if the pane
     * did not fail for this request or is no longer on screen.
     */
    fun retry(requestId: String, pane: PaneId): PaneContent? {
        val t = tracked[requestId] ?: return null
        if (pane !in t.failures) return null
        val content = live.layout.content(pane) ?: return null
        t.failures -= pane
        t.pending += pane
        t.startedAt = clock.nowMillis()
        publish(t)
        return content
    }

    /** The Restore action for a failed request, as a request to submit like any other. */
    fun restoreRequest(requestId: String, newRequestId: String, source: EditSource): EditRequest? {
        val failed = outcome(requestId) as? EditOutcome.PaneFailed ?: return null
        val restore = failed.actions.filterIsInstance<RecoveryAction.Restore>().single()
        return EditRequest(newRequestId, source, live.revision, EditOp.RestoreRevision(restore.revision))
    }

    private fun execute(request: EditRequest): EditResult {
        if (look != null && request.op is EditOp.SetTheme) {
            return reject(request, Stage.REQUEST, "Change the colors in Settings on your phone.")
        }
        val before = live
        val stale = request.baseRevision != before.revision
        val planned = when (val p = plan(request.op, before, request.confirmed)) {
            is Planned.Refused -> return reject(
                request,
                if (stale) Stage.REVISION else Stage.REQUEST,
                if (stale) staleReason() else p.reason
            )

            is Planned.Ready -> p
        }
        val candidate = planned.document

        val introduced = (candidate.openPanes + candidate.layout.panes).map { it.content }.distinct()
            .filter { c -> c != PaneContent.Empty && before.openPanes.none { it.content == c } }
        val newShortcuts =
            candidate.rail.shortcuts.filter { s -> before.rail.shortcuts.none { it.packageName == s.packageName } }
        val keeps = request.op.keepsMissingApps
        capabilityReason(
            introduced.filterNot { keeps && it is PaneContent.App },
            if (keeps) emptyList()
            else newShortcuts.map { PaneContent.App(it.packageName, HostingMode.SHORTCUT, it.label) })
            ?.let { return reject(request, Stage.CAPABILITY, it) }

        // A window coming back from being minimized (Undo, a saved screen) is as new to the driver as an added one.
        val shownBefore = before.layout.shownPanes.map { it.content }
        val appearing = (introduced + candidate.layout.shownPanes.map { it.content }
            .filter { it != PaneContent.Empty && it !in shownBefore }).distinct()
        val query = DrivingQuery(
            source = request.source,
            kind = planned.kind,
            newAppPackages = appearing.filterIsInstance<PaneContent.App>().filter { it.mode != HostingMode.SHORTCUT }
                .map { it.packageName } +
                    appearing.filterIsInstance<PaneContent.Widget>().map { it.provider.packageName },
        )
        (driving.check(query) as? DrivingVerdict.Restricted)?.let { return reject(request, Stage.DRIVING, it.reason) }

        val profiles = fitProfiles()
        // A set that was here already is no news, also where it has too little room: it can be gone to and closed.
        val existing = (listOf(before.layout to before.fullscreen) + before.sets.others.map { it.layout to null })
            .flatMap { (layout, full) -> problemsOf(before.copy(layout = layout, fullscreen = full, sets = SetShelf()), profiles) }.map { it.key }.toSet()
        // A layout saved under a name without becoming live (PutNamedScreen) passes the same rules and fit.
        val stored = planned.named?.takeIf { it.layout != candidate.layout }
        val changed = candidate.sets.others.filter { it !in before.sets.others && it.layout != before.layout }
        val problems = problemsOf(candidate, profiles).filter { it.key !in existing } +
                changed.flatMap { problemsOf(candidate.copy(layout = it.layout, fullscreen = null, sets = SetShelf()), profiles) } +
                (stored?.let { problemsOf(candidate.copy(layout = it.layout, fullscreen = null), profiles) }
                    ?: emptyList())
        if (problems.isNotEmpty()) {
            val more = if (problems.size > 1) " Plus ${problems.size - 1} more." else ""
            val reason = planned.noRoom ?: (problems.first().detail + more)
            return EditResult.Rejected(request.requestId, Stage.FIT, reason, problems)
        }

        if (stale) return reject(request, Stage.REVISION, staleReason())

        return commit(request, before, planned)
    }

    private sealed interface Planned {
        data class Ready(
            val document: ScreenDocument,
            val kind: EditKind,
            val alwaysSave: Boolean,
            val origin: Origin,
            val undoTarget: Long?,
            val undoSteps: Int,
            val named: dev.quantumbagel.autobahn.core.screen.NamedScreen? = null,
            /** Undo of temporary changes: nothing is written, the live screen returns to the saved one. */
            val discardTemporary: Boolean = false,
            /** Save: write the temporary screen under its own revision number. */
            val keepRevision: Boolean = false,
            /** Rename or delete of a saved name: stored against the saved screen, not an undo step, unsaved changes kept. */
            val namedChange: NamedChange? = null,
            /** Said instead of the first fit problem ([Plan.Ready.noRoom]). */
            val noRoom: String? = null,
            /** [EditResult.Committed.step]. */
            val step: Boolean = true,
        ) : Planned

        data class Refused(val reason: String) : Planned
    }

    /** [this] with an `activeScreen` that names no saved screen cleared (a deleted or renamed name must not dangle). */
    private fun ScreenDocument.withoutDanglingName(): ScreenDocument =
        if (activeScreen != null && state.named.none {
                ScreenNames.same(
                    it.name,
                    activeScreen
                )
            }) copy(activeScreen = null) else this

    private fun plan(op: EditOp, live: ScreenDocument, confirmed: Boolean): Planned {
        val head = state.head
        val nextSteps = minOf(StoreRules.UNDO_DEPTH, head.undoSteps + 1)
        return when (op) {
            EditOp.Save -> {
                val t = temp ?: return Planned.Refused("Nothing to save.")
                Planned.Ready(t, EditKind.SIMPLE, true, Origin.EDIT, head.revision, nextSteps, keepRevision = true)
            }

            EditOp.Undo -> {
                if (temp != null) {
                    Planned.Ready(
                        saved,
                        EditKind.SIMPLE,
                        true,
                        Origin.UNDO,
                        head.undoTarget,
                        head.undoSteps,
                        discardTemporary = true
                    )
                } else {
                    val target = head.undoTarget?.takeIf { head.undoSteps > 0 }?.let { state.entry(it) }
                        ?: return Planned.Refused("Nothing to undo.")
                    Planned.Ready(
                        target.document.withoutDanglingName().looked(),
                        EditKind.SIMPLE,
                        true,
                        Origin.UNDO,
                        target.undoTarget,
                        minOf(head.undoSteps - 1, target.undoSteps)
                    )
                }
            }

            is EditOp.RestoreRevision -> {
                val doc = state.entry(op.revision)?.document ?: recentLive[op.revision]
                ?: return Planned.Refused("That version is too old to restore.")
                Planned.Ready(
                    doc.withoutDanglingName().looked(),
                    EditKind.SIMPLE,
                    true,
                    Origin.RESTORE,
                    head.revision,
                    nextSteps
                )
            }

            else -> when (val p =
                planner.plan(op, live, activeProfile(), state.named, defaults, confirmed, fitProfiles()) {
                    keepsFitting(live, it)
                }) {
                is Plan.Refused -> Planned.Refused(p.reason)
                is Plan.Ready -> Planned.Ready(
                    p.document,
                    p.kind,
                    p.alwaysSave,
                    Origin.EDIT,
                    // Renaming or deleting a name is not a step Undo walks through: it keeps the head's undo chain.
                    // Nor is going to another set.
                    if (p.namedChange != null || !p.step) head.undoTarget else head.revision,
                    if (p.namedChange != null || !p.step) head.undoSteps else nextSteps,
                    p.named,
                    namedChange = p.namedChange,
                    noRoom = p.noRoom,
                    step = p.step && p.namedChange == null,
                )
            }
        }
    }

    /** Whether going from [before] to [candidate] would pass the fit stage. */
    private fun keepsFitting(before: ScreenDocument, candidate: ScreenDocument): Boolean {
        val profiles = fitProfiles()
        // A set that was here already is no news, also where it has too little room: it can be gone to and closed.
        val existing = (listOf(before.layout to before.fullscreen) + before.sets.others.map { it.layout to null })
            .flatMap { (layout, full) -> problemsOf(before.copy(layout = layout, fullscreen = full, sets = SetShelf()), profiles) }.map { it.key }.toSet()
        return problemsOf(candidate, profiles).all { it.key in existing }
    }

    private fun commit(request: EditRequest, before: ScreenDocument, planned: Planned.Ready): EditResult {
        val result: EditResult.Committed
        if (planned.discardTemporary) {
            temp = null
            result =
                EditResult.Committed(request.requestId, saved.revision, false, affected(before, saved), before.revision)
        } else if (request.temporary && !planned.alwaysSave) {
            val doc = planned.document.copy(revision = nextTemporaryRevision())
            temp = doc
            result = EditResult.Committed(request.requestId, doc.revision, true, affected(before, doc), before.revision)
        } else {
            val change = planned.namedChange
            val revision = if (planned.keepRevision) planned.document.revision else nextRevision()
            // A rename or delete changes the saved screen's name link only; what is unsaved is not saved by it.
            val doc = if (change != null) {
                saved.copy(activeScreen = change.remap(saved.activeScreen), revision = revision)
            } else {
                planned.document.copy(revision = revision)
            }
            val entry = HistoryEntry(
                doc,
                planned.origin,
                request.source.name,
                request.requestId,
                planned.undoTarget,
                planned.undoSteps,
                clock.nowMillis()
            )
            val transaction = StoreTransaction(
                state.head.revision,
                entry,
                planned.named,
                renamed = (change as? NamedChange.Rename)?.let { NamedRename(it.from, it.to) },
                deleted = (change as? NamedChange.Delete)?.name,
            )
            when (val r = store.commit(transaction)) {
                is CommitResult.Conflict -> {
                    state = store.read()
                    publishScreens() // the saved screen is now what the other writer left
                    return reject(
                        request,
                        Stage.REVISION,
                        "Your layout changed somewhere else. Check it and try again."
                    )
                }

                is CommitResult.Failed -> return reject(
                    request,
                    Stage.EXECUTION,
                    "Couldn't save your layout."
                )

                is CommitResult.Committed -> {
                    state = r.state
                    if (change == null) temp = null
                }
            }
            if (change != null) {
                // Unsaved changes stay unsaved but follow the name; they are different content, so a new number.
                temp = temp?.let {
                    it.copy(
                        activeScreen = change.remap(it.activeScreen),
                        revision = nextTemporaryRevision()
                    )
                }
                result =
                    EditResult.Committed(request.requestId, live.revision, temp != null, emptySet(), before.revision, step = false)
            } else {
                result = EditResult.Committed(
                    request.requestId, revision, false, affected(before, doc), before.revision,
                    step = planned.step,
                )
            }
        }
        highestRevision = maxOf(highestRevision, result.revision)
        remember(recentLive, before.revision, before)
        val awaited = Tracked(
            request.requestId,
            result.affectedPanes,
            before.revision,
            clock.nowMillis(),
            result.affectedPanes.toMutableSet(),
            result.affectedPanes.associateWith { live.layout.content(it) },
        )
        publish(awaited)
        remember(tracked, request.requestId, awaited)
        // This edit may have replaced panes an earlier one was still waiting for.
        tracked.values.forEach { if (it !== awaited) settle(it) }
        publishScreens()
        return result
    }

    /**
     * Something this screen shares with another display changed there: its look, or the saved layouts ([change] when one was
     * renamed or deleted, which this screen follows without a step for Undo). What is on this screen stays.
     */
    internal fun follow(change: NamedChange? = null) {
        state = store.read()
        val head = state.head
        val name = change?.remap(head.document.activeScreen)
        if (change != null && name != head.document.activeScreen) {
            val entry = HistoryEntry(
                head.document.copy(activeScreen = name, revision = nextRevision()),
                Origin.EDIT, EditSource.SYSTEM.name, null, head.undoTarget, head.undoSteps, clock.nowMillis(),
            )
            (store.commit(StoreTransaction(head.revision, entry)) as? CommitResult.Committed)?.let { state = it.state }
        }
        temp = temp?.let { unsaved ->
            val renamed = change?.remap(unsaved.activeScreen) ?: unsaved.activeScreen.takeIf { change == null }
            if (renamed == unsaved.activeScreen) unsaved
            else unsaved.copy(activeScreen = renamed, revision = nextTemporaryRevision())
        }
        publishScreens()
    }

    /** A number for unsaved content, reserved in the store first so a restart cannot reissue it (see the class doc). */
    private fun nextTemporaryRevision(): Long {
        val revision = nextRevision()
        if (revision > reservedUpTo) {
            val target = revision + REVISION_RESERVE_BLOCK
            // If it cannot be recorded the change still works; only the restart protection is lost.
            if (store.reserveRevisions(target)) reservedUpTo = target
        }
        return revision
    }

    private fun nextRevision(): Long {
        highestRevision = maxOf(highestRevision, state.head.revision, live.revision) + 1
        return highestRevision
    }

    /**
     * Panes whose content is new, changed or back from being minimized, and must therefore be observed appearing. A
     * minimized pane is not: no host draws it.
     */
    private fun affected(before: ScreenDocument, after: ScreenDocument): Set<PaneId> =
        after.layout.shownPanes.filter {
            it.content != PaneContent.Empty &&
                    (before.layout.content(it.id) != it.content || before.layout.isMinimized(it.id))
        }.map { it.id }.toSet()

    private fun capabilityReason(contents: List<PaneContent>, shortcuts: List<PaneContent>): String? {
        for (c in contents + shortcuts) {
            if (c is PaneContent.Tile && registry[c.tileId] == null) return "There's no tile called ${c.tileId}."
            val verdict = capability.check(c)
            if (verdict is CapabilityVerdict.Unsupported) return verdict.reason
        }
        return null
    }

    private fun staleReason(): String = "Your layout changed in the meantime. Check it and try again."

    private fun reject(request: EditRequest, stage: Stage, reason: String): EditResult.Rejected =
        EditResult.Rejected(request.requestId, stage, reason)

    private fun <K, V> remember(map: LinkedHashMap<K, V>, key: K, value: V) {
        map.remove(key)
        map[key] = value
        while (map.size > MEMORY_LIMIT) map.remove(map.keys.first())
    }

    companion object {
        /** A pane not reported this long after its edit (or retry) counts as failed. */
        const val OUTCOME_TIMEOUT_MILLIS: Long = 15_000

        /** Completed request ids, outcomes and recent live screens kept in memory. */
        const val MEMORY_LIMIT: Int = 256

        /** How many revision numbers are reserved ahead at a time for unsaved changes (one store write per block). */
        const val REVISION_RESERVE_BLOCK: Long = 64
    }
}
