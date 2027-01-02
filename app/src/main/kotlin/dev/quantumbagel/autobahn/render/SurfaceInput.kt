// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The keyboard's and accessibility services' way to what a finger does on the dashboard. A finger needs none of this.

/** Focus comes with the keyboard only, as for Android's own buttons: a touch must not leave anything lit. */
@Composable
internal fun Modifier.keyboardFocusable(interaction: MutableInteractionSource): Modifier {
    val input = LocalInputModeManager.current
    return focusProperties { canFocus = input.inputMode == InputMode.Keyboard }.focusable(interactionSource = interaction)
}

/** What has keyboard focus, clearly: Material's own tone for it is too faint over a window or on the rail. */
@Composable
internal fun Modifier.focusRing(interaction: InteractionSource, color: Color, shape: Shape): Modifier {
    val focused by interaction.collectIsFocusedAsState()
    return border(3.dp, if (focused) color else Color.Transparent, shape)
}

/**
 * A press by touch or by an accessibility service. Keys have [keyboardPress] before it, which says whether the button has the focus. With a
 * focus of its own too the knob would stop twice.
 */
internal fun Modifier.touchPress(source: MutableInteractionSource, enabled: Boolean = true, onPress: () -> Unit): Modifier =
    focusProperties { canFocus = false }.clickable(source, null, enabled, role = Role.Button, onClick = onPress)

/** For something that already handles touch and accessibility itself: the keyboard's focus, ring and press. */
@Composable
internal fun Modifier.keyboardPress(shape: Shape, onPress: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return focusRing(interaction, LocalPalette.current.accent.toColor(), shape)
        .onKeyEvent { event ->
            val press = pressOf(event.key, event.type, event.nativeKeyEvent.repeatCount)
            if (press == true) onPress()
            press != null
        }
        .keyboardFocusable(interaction)
}

/** As above for something that can also be held: a press then acts when it ends, and a hold while it is still down. */
@Composable
internal fun Modifier.keyboardPress(shape: Shape, onHold: () -> Unit, onPress: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val key = remember { PressOrHold() }
    val hold by rememberUpdatedState(onHold)
    val press by rememberUpdatedState(onPress)
    val millis = LocalViewConfiguration.current.longPressTimeoutMillis
    return onFocusChanged { if (!it.isFocused) key.cancel() }
        .focusRing(interaction, LocalPalette.current.accent.toColor(), shape)
        .onKeyEvent { event ->
            val start = pressOf(event.key, event.type, event.nativeKeyEvent.repeatCount) ?: return@onKeyEvent false
            if (start) key.down()?.let { number ->
                scope.launch {
                    delay(millis)
                    if (key.held(number)) hold()
                }
            }
            if (event.type == KeyEventType.KeyUp && key.up()) press()
            true
        }
        .keyboardFocusable(interaction)
}

/** True for the start of a press; false for the rest of it (a held key's repeats, the release); null for other keys. */
internal fun pressOf(key: Key, type: KeyEventType, repeat: Int): Boolean? = when (key) {
    Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> type == KeyEventType.KeyDown && repeat == 0
    else -> null
}

/** Nothing in here can be reached with the keyboard: it is not on screen, or something is over it. */
internal fun Modifier.outOfReach(): Modifier =
    focusProperties { canFocus = false; onEnter = { cancelFocusChange() } }.focusGroup()

/** Controls fade before the grid leaves the screen. A closing grid must never act on a new press. */
internal val Strip.acceptsPickerInput: Boolean get() = open && farness() > 0f

/** The outer gesture handler can still reverse the motion or finish a drag already in progress. */
internal fun Modifier.pickerTouches(strip: Strip): Modifier = pointerInput(strip) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (!strip.acceptsPickerInput) event.changes.forEach { it.consume() }
        }
    }
}
