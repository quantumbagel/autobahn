// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Two apps touched at once: each gets whole gestures of its own, and never a finger that is on the other one. */
class PaneFingersTest {
    private val pane = PaneFingers()

    private fun finger(id: Long, x: Float, down: Boolean = true, fresh: Boolean = false) = Finger(id, x, 10f, 1f, down, fresh)

    /** As "ACTION(index) ids at downTime". */
    private fun touches(time: Long, vararg fingers: Finger) = pane.next(fingers.toList(), time).map(::words)

    private fun words(t: PaneFingers.Touch): String {
        val action = mapOf(
            MotionEvent.ACTION_DOWN to "down", MotionEvent.ACTION_UP to "up", MotionEvent.ACTION_MOVE to "move", MotionEvent.ACTION_CANCEL to "cancel",
            MotionEvent.ACTION_POINTER_DOWN to "another", MotionEvent.ACTION_POINTER_UP to "one less",
        ).getValue(t.action and 0xff)
        return "$action(${t.action shr 8}) ${t.ids.toList()} at ${t.downTime}"
    }

    @Test
    fun aFingerThatIsNotTheFirstOnTheDisplayIsATouchOfItsOwnHere() {
        // Finger 7 has been on another app for a while. This pane is only ever told of its own.
        assertEquals(listOf("down(0) [0] at 500"), touches(500, finger(8, 100f, fresh = true)))
        assertEquals("the other one moved", emptyList<String>(), touches(508, finger(8, 100f)))
        assertEquals(listOf("move(0) [0] at 500"), touches(516, finger(8, 104f)))
        assertEquals(listOf("up(0) [0] at 500"), touches(524, finger(8, 104f, down = false)))
        assertEquals("a gesture of its own again", listOf("down(0) [0] at 700"), touches(700, finger(9, 50f, fresh = true)))
    }

    @Test
    fun twoFingersOnOneAppPinchAndEitherMayLeaveFirst() {
        touches(100, finger(1, 100f, fresh = true))
        assertEquals(listOf("another(1) [0, 1] at 100"), touches(110, finger(1, 100f), finger(2, 200f, fresh = true)))
        assertEquals(listOf("move(0) [0, 1] at 100"), touches(120, finger(1, 90f), finger(2, 210f)))
        assertEquals(listOf("one less(0) [0, 1] at 100"), touches(130, finger(1, 90f, down = false), finger(2, 210f)))
        assertEquals("the free number is used again", listOf("another(1) [1, 0] at 100"), touches(140, finger(2, 210f), finger(3, 20f, fresh = true)))
        assertEquals(
            "both in the same frame", listOf("one less(0) [1, 0] at 100", "up(0) [0] at 100"),
            touches(150, finger(2, 210f, down = false), finger(3, 20f, down = false)),
        )
    }

    @Test
    fun aGestureThatIsTakenAwayIsOverForItsFingers() {
        assertNull(pane.cancel())
        touches(100, finger(1, 100f, fresh = true))
        assertEquals("cancel(0) [0] at 100", words(pane.cancel()!!))
        assertEquals(emptyList<String>(), touches(110, finger(1, 130f)))
        assertEquals(emptyList<String>(), touches(120, finger(1, 130f, down = false)))
    }
}
