// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.view.KeyEvent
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.render.enter
import dev.quantumbagel.autobahn.render.keyboardPress
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.windows.pane.PaneCover

/**
 * Keyboard navigation stays on the window, so Escape and Back can always come out of the app.
 * Touching the app still gives it Android's own keyboard for typing.
 */
@Stable
internal class HostedKeys {
    var focused by mutableStateOf(false)
        private set
    var inside by mutableStateOf(false)
        private set

    fun focus(hasFocus: Boolean, onWindow: Boolean) {
        focused = hasFocus
        if (!onWindow) leave()
    }

    fun enter(onEnter: () -> Boolean): Boolean {
        inside = focused && onEnter()
        return inside
    }

    fun leave() {
        inside = false
    }
}

/**
 * The knob and a phone keyboard use the same entry and exit. [press] is the first action on a car
 * window's cover. [phoneLabel] also lets an accessibility service choose the window without touching it.
 */
@Composable
internal fun Modifier.hostedKeys(
    keys: HostedKeys,
    live: Boolean,
    phoneLabel: String?,
    openFullScreen: () -> Boolean,
    onEnter: () -> Boolean,
    press: () -> Unit,
    forward: (KeyEvent) -> Boolean,
): Modifier {
    val shape = RoundedCornerShape(Dash.windowCorner)
    val send by rememberUpdatedState(forward)
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    BackHandler(keys.inside, keys::leave)
    val action = if (phoneLabel == null) Modifier else {
        val label = if (keys.inside) stringResource(R.string.action_back) else stringResource(R.string.hosted_keys_action, phoneLabel)
        val open = stringResource(R.string.app_pane_open_full_screen)
        Modifier.semantics {
            role = Role.Button
            contentDescription = phoneLabel
            customActions = listOf(CustomAccessibilityAction(open, openFullScreen))
            onClick(label) {
                if (keys.inside) {
                    keys.leave()
                    true
                } else input.requestInputMode(InputMode.Keyboard) && focus.enter() && keys.enter(onEnter)
            }
        }
    }
    val within = if (!keys.inside) Modifier else Modifier.border(6.dp, LocalPalette.current.accent.toColor(), shape)
    return then(action).focusRequester(focus).onFocusChanged { keys.focus(it.hasFocus, it.isFocused) }
        .onPreviewKeyEvent { event ->
            if (!keys.inside) return@onPreviewKeyEvent false
            if (event.key == Key.Escape) {
                if (event.type == KeyEventType.KeyUp) keys.leave()
            } else {
                val navigation = event.nativeKeyEvent.navigation() ?: return@onPreviewKeyEvent false
                if (!send(navigation)) keys.leave()
            }
            true
        }
        .then(within)
        .keyboardPress(shape, onHold = {}) { if (live) keys.enter(onEnter) else press() }
}

/** The helper takes navigation keys only. Leave typing and system shortcuts with Android. */
private fun KeyEvent.navigation(): KeyEvent? {
    if (!hasNoModifiers() && !hasModifiers(KeyEvent.META_SHIFT_ON)) return null
    val code = when (keyCode) {
        KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> keyCode
        KeyEvent.KEYCODE_NUMPAD_ENTER -> KeyEvent.KEYCODE_ENTER
        KeyEvent.KEYCODE_SPACE -> KeyEvent.KEYCODE_DPAD_CENTER
        else -> return null
    }
    val shift = if (isShiftPressed) KeyEvent.META_SHIFT_ON else 0
    return KeyEvent(downTime, eventTime, action, code, repeatCount, shift)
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
