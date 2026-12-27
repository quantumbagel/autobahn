// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.link.message.KeyCode
import kotlin.math.abs

/** One key as the car screen's views get it: an Android key code, down or up, with the time its press began. */
data class ViewKey(val code: Int, val down: Boolean, val shift: Boolean, val downTime: Long, val time: Long)

/**
 * Turns the car's knob, pad and Enter into the keys Android's own focus moves with, so the car screen has one order of
 * focus whatever moves it:
 *
 * - A **turn** is Tab, or Shift+Tab to the left, once per step.
 * - A **tilt** (the four directions) moves once for every down the car sends: a car that repeats a held direction goes on
 *   moving, and one that never sends the release still moves.
 * - A **press** (the knob's centre, Enter) keeps both its edges, so a view can tell a press from a hold. A car that sends
 *   no release (its voice key has been seen to do that) gets one from [expired] after [KeyRouter.HOLD_LIMIT_MILLIS].
 *
 * [now]: the views' clock (`SystemClock.uptimeMillis`). Not thread-safe.
 */
class FocusKeys(private val now: () -> Long) {
    private class Press(val code: Int, val downTime: Long)

    private var pressed: Press? = null

    /** A press is down and still needs its release. */
    val holding: Boolean get() = pressed != null

    fun turn(steps: Int): List<ViewKey> {
        val n = minOf(abs(steps.toLong()), MAX_STEPS.toLong()).toInt()
        return List(n) { stroke(TAB, shift = steps < 0) }.flatten()
    }

    fun key(code: Int, down: Boolean): List<ViewKey> = when {
        code in DIRECTIONS -> if (down) stroke(code) else emptyList()
        code !in PRESSES -> emptyList()
        down -> {
            val t = now()
            // The same press again (a car that repeats a held key), or the other press key while one is down.
            if (pressed != null) emptyList() else {
                pressed = Press(code, t)
                listOf(ViewKey(code, true, false, t, t))
            }
        }

        else -> release { it.code == code }
    }

    /** The press has been down as long as any press may be: its release, if it is still down. */
    fun expired(): List<ViewKey> = release { true }

    /** Forgets a press that is down: the views it was meant for are told otherwise that it is over. */
    fun cancel() {
        pressed = null
    }

    private fun release(mine: (Press) -> Boolean): List<ViewKey> {
        val p = pressed?.takeIf(mine) ?: return emptyList()
        pressed = null
        return listOf(ViewKey(p.code, false, false, p.downTime, now()))
    }

    private fun stroke(code: Int, shift: Boolean = false): List<ViewKey> {
        val t = now()
        return listOf(ViewKey(code, true, shift, t, t), ViewKey(code, false, shift, t, t))
    }

    companion object {
        /** `KeyEvent.KEYCODE_TAB`. */
        const val TAB: Int = 61

        /** More steps than this in one report are not a hand on a knob. */
        const val MAX_STEPS: Int = 24

        private val DIRECTIONS = setOf(KeyCode.DPAD_UP, KeyCode.DPAD_DOWN, KeyCode.DPAD_LEFT, KeyCode.DPAD_RIGHT)
        private val PRESSES = setOf(KeyCode.DPAD_CENTER, KeyCode.ENTER)

        /** Whether [keycode] moves or presses the focus, so the app is not asked about it. */
        fun handles(keycode: Int): Boolean = keycode in DIRECTIONS || keycode in PRESSES
    }
}
