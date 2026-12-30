// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenProblem
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.screen.ThemeRef

/** Who asked for an edit. Every source takes the same path; the source is recorded, not trusted. */
enum class EditSource { TOUCH, VOICE, AUTOMATION, IMPORT, SYSTEM }

/**
 * One change to the screen, from any source. [baseRevision] is the live revision the caller computed the change
 * against; if the screen has moved on the request is rejected, never merged. [requestId] is chosen by the caller and
 * makes the request idempotent: a second submission returns the first result and never executes again.
 *
 * @param temporary apply to the live screen without saving (ignored by Save, Save as, Undo and Restore, which always
 *   act on the saved screen; also by renaming and deleting named screens, which are always stored).
 * @param confirmed the person has confirmed this edit. Required (and only checked) for a [consequential] edit: without
 *   it the edit is rejected at [Stage.REQUEST] with a sentence that asks for confirmation, so an assistant or an
 *   automation cannot delete a saved screen by accident. Ignored by every other edit.
 */
data class EditRequest(
    val requestId: String,
    val source: EditSource,
    val baseRevision: Long,
    val op: EditOp,
    val temporary: Boolean = false,
    val confirmed: Boolean = false,
) {
    /**
     * True when this edit cannot be undone and callers should ask the person first ([EditOp.consequential]). A UI or
     * the assistant reads this before submitting, to decide whether to show a confirmation.
     */
    val consequential: Boolean get() = op.consequential
}

/** What an edit does. Pane-moving operations act on the arrangement of the active display's size class. */
sealed interface EditOp {
    /**
     * True for an edit that [Undo][EditOp.Undo] cannot reverse (deleting a named screen). Such an edit needs
     * [EditRequest.confirmed]. Everything else is undoable or restorable and is false.
     */
    val consequential: Boolean get() = false

    /**
     * True for an edit that brings a whole layout back (a saved one, an earlier one, a backup). An app in it that cannot
     * run here now, because it is not installed or App windows is off, keeps its window: the host says so there and
     * offers a way on. An edit that puts one app somewhere is refused instead, with the capability check's reason.
     */
    val keepsMissingApps: Boolean get() = false

    data class ReplaceContent(val pane: PaneId, val content: PaneContent) : EditOp

    /** A new pane on [side] of [beside] (of the whole screen when null); [newPane] chooses its id. */
    data class AddPane(
        val content: PaneContent,
        val beside: PaneId? = null,
        val side: Side = Side.END,
        val newPane: PaneId? = null
    ) : EditOp

    /**
     * The windows of [root], and only those, in [set] (the one on screen when null), as the active display's shape shows them. [new] is
     * what windows show that aren't open yet, by the ids `ScreenDocument.paneIdFor` gives. Windows that leave the set stay open.
     */
    data class Arrange(
        val root: LayoutNode,
        val new: Map<PaneId, PaneContent> = emptyMap(),
        val ground: PaneId? = null,
        val set: Int? = null,
    ) : EditOp

    /** Another set on screen. Not a step for Undo: nothing has changed but where you are. */
    data class VisitSet(val set: Int) : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }

    /** A set of its own for [content], shown at once unless [shown] is false. If it has one already, that is the set. */
    data class NewSet(val content: PaneContent, val shown: Boolean = true) : EditOp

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

    /**
     * Takes [pane] off screen on every display without closing it: its id, content and place in every arrangement stay
     * ([ScreenLayout.minimizedPanes]). Never the only one shown. Until it is restored, edits must also keep fitting with it
     * back, so [RestorePane] cannot be refused for lack of room.
     */
    data class MinimizePane(val pane: PaneId) : EditOp

    /** Puts a minimized [pane] back in its place and leaves full screen, so it is seen. */
    data class RestorePane(val pane: PaneId) : EditOp

    /** Drags a divider by [deltaDp] (positive: towards end/bottom), clamped so both sides keep their minimum. */
    data class ResizeDivider(val divider: DividerRef, val deltaDp: Double) : EditOp

    /** Makes the two sides of a divider equal, or as near to it as their minimums allow. */
    data class BalanceDivider(val divider: DividerRef) : EditOp

    data class SetWeights(val splitPath: List<Int>, val weights: List<Double>) : EditOp

    /** Gives [sizeClass] its own arrangement; null for compact goes back to sharing the wide one. */
    data class SetArrangement(val sizeClass: SizeClass, val root: LayoutNode?) : EditOp

    /**
     * Gives the displays of [shape] their own arrangement. `null` removes it, so they fall back (portrait to compact,
     * compact landscape to wide); the wide arrangement cannot be removed. This is how a portrait phone gets an
     * arrangement of its own instead of sharing the compact one with the 800 × 480 dp car.
     */
    data class SetShapeArrangement(val shape: DisplayShape, val root: LayoutNode?) : EditOp

    /** Shows [pane] alone. A minimized pane is restored by it, which asks as much of the driver as [RestorePane]. */
    data class Fullscreen(val pane: PaneId) : EditOp

    /** Restores the arrangement after [Fullscreen]. */
    data object ExitFullscreen : EditOp

    data class PinShortcut(val packageName: String, val label: String? = null, val index: Int? = null) : EditOp

    /** Removes a rail item by id (`app:<package>`); Home and Talk cannot be removed. */
    data class UnpinShortcut(val itemId: String) : EditOp

    /** An explicit choice of rail edge, on every display. */
    data class SetDockPosition(val position: DockPosition) : EditOp

    /** Gives the rail edge back to the display's shape (the side, or the bottom on portrait). */
    data object UseDefaultDock : EditOp

    data class SetTheme(val theme: ThemeRef) : EditOp

    /** Replaces the whole layout (and optionally rail and theme), as an import does ([keepsMissingApps]). */
    data class ReplaceScreen(
        val layout: ScreenLayout,
        val rail: RailConfig? = null,
        val theme: ThemeRef? = null,
        override val keepsMissingApps: Boolean = false,
    ) : EditOp

    /** Saves the live layout under [name] and saves the live screen. */
    data class SaveAs(val name: String) : EditOp

    data class SwitchTo(val name: String) : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }

    /**
     * Renames the saved screen [from] to [to] (names compare case-insensitively). Rejected when there is no [from], when
     * [to] is not a valid name, or when another saved screen already has that name. If it is the active screen, the live
     * screen follows the new name. Unsaved changes are left alone.
     */
    data class RenameScreen(val from: String, val to: String) : EditOp

    /**
     * Deletes the saved screen [name]. **Not undoable** (Undo steps through the live screen's revisions, not through the
     * set of saved names), so it is [consequential] and needs [EditRequest.confirmed]. If [name] is the active screen,
     * the live layout stays exactly as it is and is simply no longer associated with a saved name
     * (`activeScreen` becomes null); it can be saved again under any name. Unsaved changes are left alone.
     */
    data class DeleteScreen(val name: String) : EditOp {
        override val consequential: Boolean get() = true
    }

    /**
     * Saves [layout] under [name] **without changing the live screen** (an imported profile's saved screens, say).
     * Like a rename it is not an Undo step and leaves unsaved changes alone. [layout] must pass the same document
     * rules and fit as the live screen. Replacing a saved screen of that name loses its old layout for good, so with
     * [replace] it is [consequential] and needs [EditRequest.confirmed]; without [replace] an existing name is refused.
     */
    data class PutNamedScreen(val name: String, val layout: ScreenLayout, val replace: Boolean = false) : EditOp {
        override val consequential: Boolean get() = replace
    }

    /** The default screen, rail and theme. */
    data object Reset : EditOp

    /** Saves temporary changes. */
    data object Save : EditOp

    /** See [ScreenEditor] for the exact Undo rules. */
    data object Undo : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }

    /** Brings back the content of an earlier revision (saved, or a recent live one) as a new revision. */
    data class RestoreRevision(val revision: Long) : EditOp {
        override val keepsMissingApps: Boolean get() = true
    }
}

/** The pipeline's stages, in the order they run. */
enum class Stage {
    /** The request does not apply to this screen (unknown pane, unknown name, nothing to undo). */
    REQUEST,
    CAPABILITY,
    DRIVING,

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
     * The screen is now [revision] (saved, unless [temporary]). [affectedPanes] are the panes whose content must now
     * appear; [ScreenEditor.outcome] resolves once the host has reported them. [step]: one Undo takes it back. Going to
     * another set and naming a layout are no steps.
     */
    data class Committed(
        override val requestId: String,
        val revision: Long,
        val temporary: Boolean,
        val affectedPanes: Set<PaneId>,
        val previousRevision: Long,
        val step: Boolean = true,
    ) : EditResult
}

/** What the user can do about a pane that did not appear. */
sealed interface RecoveryAction {
    /** Ask the host to show the same content again. */
    data class Retry(val pane: PaneId) : RecoveryAction

    /** Put the screen back as it was before the edit. */
    data class Restore(val revision: Long) : RecoveryAction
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
        val actions: List<RecoveryAction>,
    ) : EditOutcome
}
