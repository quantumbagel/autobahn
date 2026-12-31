// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.core.screen.DockPosition
import kotlinx.coroutines.flow.first

/** Handles for tests, also as resource ids: the dimmed windows behind a question, and Talk's page. */
internal const val TAG_SCRIM = "sheet_scrim"
internal const val TAG_TALK_PANEL = "talk_panel"

/** The edge's room, on the side `:core` draws it on in every language. */
internal fun RailEdge.room(): PaddingValues = when (dock) {
    DockPosition.START -> PaddingValues.Absolute(left = thickness)
    DockPosition.END -> PaddingValues.Absolute(right = thickness)
    DockPosition.TOP -> PaddingValues.Absolute(top = thickness)
    DockPosition.BOTTOM -> PaddingValues.Absolute(bottom = thickness)
    null -> PaddingValues()
}

/** No movement: animations are off in Android. Driving state does not matter. */
internal fun surfaceStill(animations: Boolean = animationsOn()): Boolean = !animations
