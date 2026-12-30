// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.view.KeyEvent

/**
 * The keys that may go into a hosted app: those that move its focus and press what has it, nothing that types, and none
 * of Android's own (Back has a call of its own; Home and the like are never sent).
 */
internal object PaneKeys {
    private val ACCEPTED = setOf(
        KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
    )

    private const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON or KeyEvent.META_SHIFT_RIGHT_ON

    /** Ctrl and L, and nothing else with Ctrl: it opens a browser's address bar. */
    private const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

    /** Why a key is refused; null when it may be sent. Only Shift may be held with one, to go backwards with Tab. */
    fun refusal(action: Int, keyCode: Int, metaState: Int): String? = when {
        keyCode == KeyEvent.KEYCODE_L && metaState == CTRL && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) -> null
        keyCode !in ACCEPTED -> "key $keyCode does not move or press focus"
        action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP -> "not a key action: $action"
        metaState and SHIFT.inv() != 0 -> "only Shift may be held"
        else -> null
    }
}
