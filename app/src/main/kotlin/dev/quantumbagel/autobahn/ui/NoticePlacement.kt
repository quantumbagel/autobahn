// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.NoticeKind

/** The edge of the window a notice (the snackbar, the pane-failed bar) is shown along. */
enum class NoticeEdge { TOP, BOTTOM }

/**
 * Where notices go. A sheet is a card along the bottom edge, so a notice shown while one is open goes to the top:
 * along the bottom it lay over the sheet's last row (seen on a tablet: "Layout changed, Undo" over Settings in the Home
 * menu, for the ten seconds it stays).
 */
object NoticePlacement {
    /** The editor already offers Undo. Don't cover its actions or a newly opened sheet with routine feedback. */
    fun redundant(ui: HomeUiState, onCar: Boolean): Boolean {
        if (!ui.editingOn(onCar) && ui.sheetFor(onCar) == null) return false
        // A warning is not routine, and nothing else on screen gives it.
        if (ui.notice?.tooSmallOn?.isNotEmpty() == true || ui.notice?.tooSmallFor != null) return false
        return when (ui.notice?.kind) {
            NoticeKind.CHANGED, NoticeKind.SAVED, NoticeKind.UNDONE -> true
            else -> false
        }
    }
    /**
     * [barAlongBottom]: edit mode's bar (or the "doesn't fit" bar) lies along the bottom, where the notice would cover
     * Done and the other actions (seen in edit mode right after a reset: "Layout reset, Undo" over the bar).
     */
    fun edge(sheetOpen: Boolean, barAlongBottom: Boolean = false): NoticeEdge =
        if (sheetOpen || barAlongBottom) NoticeEdge.TOP else NoticeEdge.BOTTOM
}
