// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenProblem
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** Who asked for an edit. Every source takes the same path; the source is recorded, not trusted. */
enum class EditSource { TOUCH, VOICE, AUTOMATION, SYSTEM }

/**
 * One change to the screen, from any source. [baseRevision] is the live revision the caller computed the change
 * against; if the screen has moved on the request is rejected, never merged. [requestId] is chosen by the caller and
 * makes the request idempotent: a second submission returns the first result and never executes again.
 */
data class EditRequest(
    val requestId: String,
    val source: EditSource,
    val baseRevision: Long,
    val op: EditOp,
)

/** What an edit does. Pane-moving operations act on the arrangement of the active display's size class. */
sealed interface EditOp {
    /**
     * True for an edit that brings whole windows back (another set, an earlier screen). An app in it that cannot
     * run here now, because it is not installed or App windows is off, keeps its window: the host says so there and
     * offers a way on. An edit that puts one app somewhere is refused instead, with the capability check's reason.
     */
    val keepsMissingApps: Boolean get() = false

    data class ReplaceContent(val pane: PaneId, val content: PaneContent) : EditOp

    /** A new pane on [side] of [beside] (of the whole screen when null). */
    data class AddPane(
        val content: PaneContent,
        val beside: PaneId? = null,
        val side: Side = Side.END,
    ) : EditOp

    /**
     * The windows of [root], and only those, in [set] (the one on screen when null), as the active display's shape shows them. [new] is
     * what windows show that aren't open yet, by the ids `ScreenDocument.paneIdFor` gives. Of the windows that go, those in [tuck] stay in
     * the set, out of sight, and the others leave it and stay open. [moved] came out of set [from] and isn't there any more. With [visit]
     * the set is on screen afterwards.
     */
    data class Arrange(
        val root: LayoutNode,
        val new: Map<PaneId, PaneContent> = emptyMap(),
        val ground: PaneId? = null,
        val set: Int? = null,
        val tuck: List<PaneId> = emptyList(),
        val moved: PaneId? = null,
        val from: Int? = null,
        val visit: Boolean = false,
    ) : EditOp

    /** [pane] out of [set], tucked or not. It stays open. A set it was alone in goes, unless that is the only one. */
    data class TakeOut(val pane: PaneId, val set: Int) : EditOp

    /** Another set on screen. Not a step for Undo: nothing has changed but where you are. */
    data class VisitSet(val set: Int) : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }

    /** A set of its own for [content], shown at once unless [shown] is false. If it has one already, that is the set. It leaves set [from]. */
    data class NewSet(val content: PaneContent, val shown: Boolean = true, val from: Int? = null) : EditOp

    /** Its apps stay open. The only set can't be closed. */
    data class CloseSet(val set: Int) : EditOp

    data class MoveSet(val set: Int, val to: Int) : EditOp

    /** Closes what is open as [pane] in every set. */
    data class CloseApp(val pane: PaneId) : EditOp

    /** Removes the pane; the last pane shown is emptied instead, as a screen always has one. */
    data class ClosePane(val pane: PaneId) : EditOp

    data class MovePane(val pane: PaneId, val beside: PaneId, val side: Side) : EditOp

    data class SwapPanes(val first: PaneId, val second: PaneId) : EditOp

    /**
     * Moves [pane] along the whole outer [edge] of the active display's arrangement. It trades places with the window
     * that spans that edge or the opposite one, so the slots keep their sizes; when there is none, or that does not fit,
     * it takes half and the others share the rest ([dev.quantumbagel.autobahn.core.screen.dockings]).
     */
    data class DockPane(val pane: PaneId, val edge: Side) : EditOp

    /** Shows [pane] alone. */
    data class Fullscreen(val pane: PaneId) : EditOp

    /** Restores the arrangement after [Fullscreen]. */
    data object ExitFullscreen : EditOp

    /** An explicit choice of rail edge, on every display. */
    data class SetDockPosition(val position: DockPosition) : EditOp

    /** Gives the rail edge back to the display's shape (the side, or the bottom on portrait). */
    data object UseDefaultDock : EditOp

    data class SetTheme(val theme: ThemeRef) : EditOp

    /** Replaces the whole layout. The rail and the look stay. */
    data class ReplaceScreen(val layout: ScreenLayout) : EditOp

    /** The default screen, rail and theme. */
    data object Reset : EditOp

    /** See [ScreenEditor] for the exact Undo rules. */
    data object Undo : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }

    /** Brings back the content of an earlier revision as a new one. */
    data class RestoreRevision(val revision: Long) : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }
}

/** The pipeline's stages, in the order they run. */
enum class Stage {
    /** The request does not apply to this screen (unknown pane, nothing to undo). */
    REQUEST,
    CAPABILITY,

    /** Document rules and fit on every target display. */
    FIT,
    REVISION,

    /** The store could not write. */
    EXECUTION,
}

/** The immediate answer to a request. */
sealed interface EditResult {
    val requestId: String

    /** Nothing changed. [reason] is a sentence the user can act on; [problems] lists every fit problem. */
    data class Rejected(
        override val requestId: String,
        val stage: Stage,
        val reason: String,
        val problems: List<ScreenProblem> = emptyList(),
    ) : EditResult

    /**
     * The screen is now [revision]. [affectedPanes] are the panes whose content must now
     * appear; [ScreenEditor.outcome] resolves once the host has reported them. [step]: one Undo takes it back. Going to
     * another set is no step.
     */
    data class Committed(
        override val requestId: String,
        val revision: Long,
        val affectedPanes: Set<PaneId>,
        val previousRevision: Long,
        val step: Boolean = true,
    ) : EditResult
}

data class PaneFailure(val pane: PaneId, val reason: String)

/** The observed outcome of a committed edit, as the host reports panes appearing or failing. */
sealed interface EditOutcome {
    val requestId: String

    data class Pending(override val requestId: String, val waitingFor: Set<PaneId>) : EditOutcome

    data class AllAppeared(override val requestId: String, val panes: Set<PaneId>) : EditOutcome

    /** The change was saved but [failures] did not appear. */
    data class PaneFailed(
        override val requestId: String,
        val failures: List<PaneFailure>,
    ) : EditOutcome
}
