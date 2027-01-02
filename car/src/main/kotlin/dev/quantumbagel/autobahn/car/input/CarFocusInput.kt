// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import dev.quantumbagel.autobahn.car.output.CarScreen

/**
 * How the person is using the car picture: with a finger, or with the knob, the pad and keys. Compose lets controls take
 * focus only in the second, so a touch never leaves anything lit. This stands in for Android's own touch mode in the car
 * screen: the car's input goes straight into our views and Android never hears of it. Main thread.
 */
class CarInputMode : InputModeManager {
    override var inputMode: InputMode by mutableStateOf(InputMode.Touch)
        private set

    /** The screen's content says whether any control of it has focus. */
    var hasFocus: Boolean = false

    /** Counts presses that only ask the content to show the focus. A release never makes such a request. */
    var asked: Int by mutableIntStateOf(0)
        private set

    private val delivered = mutableSetOf<Int>()
    private var questionAt: Int? = null

    /** A question can appear while a key is down, or while a focus request for the old screen is pending. */
    fun surfaceChanged(asks: Boolean) {
        delivered.clear()
        questionAt = if (asks) asked else null
    }

    val waitingForKey: Boolean get() = questionAt == asked
    val waitingForFocus: Boolean get() = questionAt != null

    /** The question has taken focus. */
    fun endWait() {
        questionAt = null
    }

    /** Only a key whose down reached this screen may release here, even if focus arrived between the two. */
    internal fun forward(code: Int, down: Boolean): Boolean {
        val lit = inputMode == InputMode.Keyboard && hasFocus && !waitingForFocus
        if (!down) return delivered.remove(code) && lit
        requestInputMode(InputMode.Keyboard)
        if (lit) delivered += code else asked++
        return lit
    }

    override fun requestInputMode(inputMode: InputMode): Boolean {
        if (inputMode == InputMode.Touch) delivered.clear()
        this.inputMode = inputMode
        return true
    }
}

/**
 * The car's knob, pad and Enter into **our own** view hierarchy, as [CarInput] does with touches: no injection and no
 * permission. The first of them after a touch only shows where the focus is.
 */
class CarFocusInput(private val screen: () -> CarScreen?) {
    private val keys = FocusKeys { SystemClock.uptimeMillis() }
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { send(keys.expired()) }

    @MainThread
    fun onTurn(steps: Int) = send(keys.turn(steps))

    @MainThread
    fun onKey(keycode: Int, down: Boolean) {
        send(keys.key(keycode, down))
        handler.removeCallbacks(expire)
        if (keys.holding) handler.postDelayed(expire, KeyRouter.HOLD_LIMIT_MILLIS)
    }

    /** The car took its screen back, or the session ended: nothing stays pressed or lit. */
    @MainThread
    fun cancel() {
        handler.removeCallbacks(expire)
        keys.cancel()
        screen()?.inputMode?.requestInputMode(InputMode.Touch)
    }

    private fun send(events: List<ViewKey>) {
        val s = screen()?.takeIf { it.isShowing } ?: return
        events.forEach { s.dispatch(it.toKeyEvent()) }
    }

    private fun ViewKey.toKeyEvent() = KeyEvent(
        downTime, time, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0,
        if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0,
        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
    )
}
