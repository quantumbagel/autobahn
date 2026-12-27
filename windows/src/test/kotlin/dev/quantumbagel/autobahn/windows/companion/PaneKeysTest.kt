// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.view.KeyEvent
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaneKeysTest {
    private fun down(code: Int, meta: Int = 0) = PaneKeys.refusal(KeyEvent.ACTION_DOWN, code, meta)

    @Test
    fun onlyKeysThatMoveOrPressFocusGoIntoAnApp() {
        assertNull(down(KeyEvent.KEYCODE_TAB))
        assertNull(down(KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(PaneKeys.refusal(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
        for (code in listOf(KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_APP_SWITCH)) {
            assertNotNull("key $code", down(code))
        }
    }

    @Test
    fun onlyShiftMayBeHeldAndOnlyEdgesAreSent() {
        assertNull(down(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON))
        assertNotNull(down(KeyEvent.KEYCODE_TAB, KeyEvent.META_ALT_ON))
        assertNotNull(down(KeyEvent.KEYCODE_TAB, KeyEvent.META_CTRL_ON))
        @Suppress("DEPRECATION")
        assertNotNull(PaneKeys.refusal(KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_TAB, 0))
    }
}
