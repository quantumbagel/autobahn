// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.render.keyboardPress
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.windows.pane.PaneCover

/**
 * Whether the car's knob works in a hosted app or on its window. On the window, a press goes in; in the app, turning and
 * pressing are the app's own, and Back comes out again. The focus itself stays on the window all the while, so whatever
 * takes it away (a sheet, Talk, the window closing) ends this too.
 */
@Stable
internal class HostedKeys {
    var inside by mutableStateOf(false)
        private set

    /** True when the app took the keys: it runs here and may be operated. */
    fun enter(live: Boolean): Boolean {
        inside = live
        return live
    }

    fun leave() {
        inside = false
    }
}

/**
 * The keys of a hosted app's window on the car display. [live]: the app itself is on screen and may be operated. Pressing
 * anything else is [press] (its cover's first button, if any). [forward] sends one edge of a key into the app.
 */
@Composable
internal fun Modifier.hostedKeys(
    keys: HostedKeys,
    live: Boolean,
    onEnter: () -> Unit,
    press: () -> Unit,
    hold: () -> Unit,
    forward: (android.view.KeyEvent) -> Boolean,
): Modifier {
    val shape = RoundedCornerShape(Dash.windowCorner)
    val send by rememberUpdatedState(forward)
    LaunchedEffect(live) { if (!live) keys.leave() }
    BackHandler(keys.inside, keys::leave)
    val within = if (!keys.inside) Modifier else Modifier.border(6.dp, LocalPalette.current.accent.toColor(), shape)
    return onFocusChanged { if (!it.isFocused) keys.leave() }
        .onPreviewKeyEvent { event ->
            if (!keys.inside) return@onPreviewKeyEvent false
            if (event.key == Key.Escape) {
                if (event.type == KeyEventType.KeyDown) keys.leave()
            } else if (!send(event.nativeKeyEvent)) keys.leave()
            true
        }
        .then(within)
        .keyboardPress(shape, onHold = hold) { if (keys.enter(live)) onEnter() else press() }
}

/**
 * What a window says instead of its app, for the knob: `:windows` writes the same words itself, but its buttons are
 * Android's, which take no focus on a display that is also touched.
 */
@Composable
internal fun KeyCover(cover: PaneCover, onAction: () -> Unit, onSecondAction: () -> Unit) {
    val input = LocalInputModeManager.current
    if (input.inputMode != InputMode.Keyboard) return
    val palette = LocalPalette.current
    val type = MaterialTheme.typography
    Box(Modifier.fillMaxSize().background(palette.surface.toColor()), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(Dash.space3),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            Text(cover.message.toString(), style = type.titleLarge, color = palette.onSurface.toColor(), textAlign = TextAlign.Center)
            cover.detail?.let {
                Text(it.toString(), style = type.bodyLarge, color = palette.onSurfaceMuted.toColor(), textAlign = TextAlign.Center)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dash.space2, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(Dash.space2),
            ) {
                cover.action?.let { PrimaryButton(it.toString(), onAction) }
                cover.secondAction?.let { SecondaryButton(it.toString(), onSecondAction) }
            }
        }
    }
}
