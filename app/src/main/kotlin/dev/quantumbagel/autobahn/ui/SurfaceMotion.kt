// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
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

/**
 * With a keyboard, focuses the first control inside [focus] after [key] changed what is there, if the pressed control
 * went away with it ([lost]); the next Tab would otherwise start behind the surface. A control that is still there, such
 * as Apps on the edge, keeps its focus, and after a touch nothing is focused.
 */
@Composable
internal fun RecoverFocus(focus: FocusRequester, key: Any?, lost: Boolean) {
    val input = LocalInputModeManager.current
    LaunchedEffect(focus, key) {
        if (!lost || input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        // The new controls can take focus once they have been placed.
        withFrameNanos {}
        focus.requestFocus()
    }
}
