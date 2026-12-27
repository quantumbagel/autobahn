// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.Stage

/** What a notice is about; the UI picks the title from string resources by kind. */
enum class NoticeKind(val undoable: Boolean = false) {
    /** "Too small for <subject>": the detail is `:core`'s fit sentence. */
    REJECTED_FIT,

    /** The driving check refused the edit; the detail is the gate's sentence. */
    REJECTED_DRIVING,
    REJECTED_CAPABILITY,
    REJECTED_REQUEST,
    REJECTED_REVISION,
    SAVE_FAILED,

    /** Edit mode or a picker was refused by the driving policy; the detail is the policy's summary. */
    EDITING_BLOCKED,

    /** Opening another app (a rail shortcut) was refused by the driving policy; the detail is `:vehicle`'s sentence. */
    LAUNCH_BLOCKED,
    CHANGED(undoable = true),
    SAVED(undoable = true),
    SAVED_AS(undoable = true),
    SWITCHED(undoable = true),

    /** A saved layout now holds what is on screen; [Notice.undo] puts its old copy back. */
    UPDATED(undoable = true),

    /** A car's own layout could not be opened on connecting; the detail is the reason. */
    SWITCH_REFUSED,

    /** The changes to a saved layout were dropped. */
    REVERTED(undoable = true),
    RESET(undoable = true),

    /** A saved screen got a new name (not an undo step in `:core`). */
    RENAMED,

    /** A saved screen was deleted, after the person confirmed (it cannot be undone). */
    DELETED,
    UNDONE,

    /** The screen was put back as it was before a change whose app did not appear. */
    RESTORED,

    /** The stored screens could not be read; the detail says what was used instead. */
    STORE_RECOVERED,

    /** Storage could not be opened at all; changes last only until the app closes. */
    STORE_UNAVAILABLE,

    /** The change was saved but an app pane did not appear; [Notice.recovery] offers Retry and Restore. */
    PANE_FAILED,

    /** An app pane missed a stage's deadline and `:windows` is trying once more; the detail is its sentence. */
    PANE_RETRYING,

    /** An automation's own words, which the person wrote. */
    MESSAGE,

    /** Something failed that nobody caught; Home keeps working. The detail is the failure's class name only. */
    INTERNAL_PROBLEM,
}

/**
 * Retry and Restore for a saved change whose app pane did not appear (`:core`'s `EditOutcome.PaneFailed`), with
 * `:windows`' typed reason when the failure came from there.
 */
data class PaneRecovery(
    val requestId: String,
    val pane: dev.quantumbagel.autobahn.core.screen.PaneId,
    val canRestore: Boolean,
    val failure: dev.quantumbagel.autobahn.windows.pane.PaneFailure? = null,
)

/** A message for the user. [subject] fills the title (a display or screen name); [detail] is a full sentence. */
data class Notice(
    val id: Long,
    val kind: NoticeKind,
    val subject: String? = null,
    val detail: String? = null,
    val offerUndo: Boolean = false,
    val recovery: PaneRecovery? = null,
    /** Car displays nobody has connected that the change made the layout too small for: a warning, not a refusal. */
    val tooSmallOn: Set<ArrangeTarget> = emptySet(),
    /** A car the person has that the change made the layout too small for: a warning too. */
    val tooSmallFor: String? = null,
    /** What the notice's Undo does. */
    val undo: HomeIntent = EditIntent.Undo,
    /** A switch left changes behind that no saved layout has: whose, or "" for a layout that was never saved. */
    val left: String? = null,
    /** The layout's revision after the change this is about; null when it is about something else. */
    val revision: Long? = null,
)

/**
 * How a rejected edit is explained: the stage picks the title and `:core`'s sentence is the detail, unchanged, so the
 * user reads the pipeline's own reason ("Counter needs more room on Compact car."). A fit problem names the display it
 * concerns.
 */
object RejectionPresenter {
    fun present(id: Long, rejected: EditResult.Rejected): Notice {
        val kind = when (rejected.stage) {
            Stage.FIT -> NoticeKind.REJECTED_FIT
            Stage.DRIVING -> NoticeKind.REJECTED_DRIVING
            Stage.CAPABILITY -> NoticeKind.REJECTED_CAPABILITY
            Stage.REQUEST -> NoticeKind.REJECTED_REQUEST
            Stage.REVISION -> NoticeKind.REJECTED_REVISION
            Stage.EXECUTION -> NoticeKind.SAVE_FAILED
        }
        val subject = if (rejected.stage == Stage.FIT) rejected.problems.firstNotNullOfOrNull { it.profile } else null
        return Notice(id, kind, subject = subject, detail = rejected.reason)
    }
}
