// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneNotice

/**
 * What a pane says, briefly and without a dialog, when a tap, Back or focus did not reach its app, from `:windows`'
 * [PaneNotice.InputDeclined]. Pure. `:windows` already sends at most one notice a second per pane (the rest are counted in
 * `suppressed`), and the pane shows one hint at a time, refreshed rather than stacked, so somebody tapping repeatedly sees one
 * steady line.
 */
object DeclineHints {
    /** How long a hint stays on the pane after the last declined input. */
    const val SHOWN_MILLIS = 3_000L

    @StringRes
    fun hint(reason: DeclineReason): Int = when (reason) {
        // The gate says no for a pane that is not drawn live.
        DeclineReason.INTERACTION_GATE, DeclineReason.NOT_INTERACTIVE -> R.string.app_pane_declined_not_interactive
        DeclineReason.APP_LEFT -> R.string.app_pane_declined_app_left
        DeclineReason.DENIED_SURFACE -> R.string.app_pane_declined_denied_surface
        DeclineReason.SETTLING -> WindowsR.string.windows_input_declined_settling
        DeclineReason.NO_TARGET, DeclineReason.BACKLOG -> WindowsR.string.windows_input_declined_lost
    }

    /** The hint for [notice] when it is a declined input; null for every other notice. */
    @StringRes
    fun of(notice: PaneNotice): Int? = (notice as? PaneNotice.InputDeclined)?.let { hint(it.reason) }
}
