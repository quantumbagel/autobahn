// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneNotice

/** What a pane says, briefly and without a dialog, when a tap, Back or focus did not reach its app. */
sealed interface DeclineHint {
    /** `:vehicle`'s own sentence: what is unavailable, why, and when it comes back. */
    data class Driving(val sentence: String) : DeclineHint

    /** A short plain reason from `strings.xml`. */
    data class Plain(@get:StringRes val text: Int) : DeclineHint
}

/**
 * Maps `:windows`' [PaneNotice.InputDeclined] to [DeclineHint]. Pure. `:windows` already sends at most one notice a
 * second per pane (the rest are counted in `suppressed`), and the pane shows one hint at a time, refreshed rather than
 * stacked, so a driver tapping repeatedly sees one steady line.
 */
object DeclineHints {
    /** How long a hint stays on the pane after the last declined input. */
    const val SHOWN_MILLIS = 3_000L

    /**
     * [restrictedSentence] is `:vehicle`'s sentence for arbitrary app interaction, or null when that is allowed now
     * (the gate also says no for a pane that is not drawn live; that is not the car's doing).
     */
    fun hint(reason: DeclineReason, restrictedSentence: () -> String?): DeclineHint = when (reason) {
        DeclineReason.INTERACTION_GATE ->
            restrictedSentence()?.takeIf { it.isNotBlank() }?.let { DeclineHint.Driving(it) }
                ?: DeclineHint.Plain(R.string.app_pane_declined_not_interactive)

        DeclineReason.NOT_INTERACTIVE -> DeclineHint.Plain(R.string.app_pane_declined_not_interactive)
        DeclineReason.APP_LEFT -> DeclineHint.Plain(R.string.app_pane_declined_app_left)
        DeclineReason.DENIED_SURFACE -> DeclineHint.Plain(R.string.app_pane_declined_denied_surface)
        DeclineReason.SETTLING -> DeclineHint.Plain(WindowsR.string.windows_input_declined_settling)
        DeclineReason.NO_TARGET, DeclineReason.BACKLOG -> DeclineHint.Plain(WindowsR.string.windows_input_declined_lost)
    }

    /** The hint for [notice] when it is a declined input; null for every other notice. */
    fun of(notice: PaneNotice, restrictedSentence: () -> String?): DeclineHint? =
        (notice as? PaneNotice.InputDeclined)?.let { hint(it.reason, restrictedSentence) }
}
