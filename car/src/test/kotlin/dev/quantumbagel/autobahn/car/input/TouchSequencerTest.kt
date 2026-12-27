// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import android.view.MotionEvent
import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.TouchPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchSequencerTest {
    private var t = 1_000L
    private val seq = TouchSequencer { t }

    private fun p(id: Int, x: Int, y: Int, outside: Boolean = false) = TouchPoint(id, x, y, x, y, outside)

    private fun touch(action: Int, index: Int, vararg pts: TouchPoint): List<PointerEvent> {
        t += 10
        return seq.onTouch(CarEvent.Touch(action, index, pts.toList(), 0))
    }

    private fun List<PointerEvent>.actions() = map { it.action }

    @Test
    fun actionValuesAreThePlatformOnes() {
        assertEquals(MotionEvent.ACTION_DOWN, PointerAction.DOWN)
        assertEquals(MotionEvent.ACTION_UP, PointerAction.UP)
        assertEquals(MotionEvent.ACTION_MOVE, PointerAction.MOVE)
        assertEquals(MotionEvent.ACTION_CANCEL, PointerAction.CANCEL)
        assertEquals(MotionEvent.ACTION_POINTER_DOWN, PointerAction.POINTER_DOWN)
        assertEquals(MotionEvent.ACTION_POINTER_UP, PointerAction.POINTER_UP)
        assertEquals(TouchAction.DOWN, PointerAction.DOWN)
        assertEquals(TouchAction.POINTER_UP, PointerAction.POINTER_UP)
    }

    @Test
    fun aSingleTapIsDownThenUpWithOneDownTime() {
        val down = touch(TouchAction.DOWN, 0, p(0, 100, 50)).single()
        assertEquals(PointerAction.DOWN, down.action)
        assertEquals(listOf(SynthPointer(0, 100f, 50f)), down.pointers)
        val up = touch(TouchAction.UP, 0, p(0, 101, 50)).single()
        assertEquals(PointerAction.UP, up.action)
        assertEquals(down.downTime, up.downTime)
        assertTrue(up.eventTime > down.eventTime)
        assertEquals(101f, up.pointers.single().x)
        assertFalse(seq.gestureOpen)
    }

    @Test
    fun aDragMovesAndRepeatedPositionsAreNotResent() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        val m1 = touch(TouchAction.MOVED, 0, p(0, 20, 10))
        val same = touch(TouchAction.MOVED, 0, p(0, 20, 10))
        val m2 = touch(TouchAction.MOVED, 0, p(0, 30, 12))
        val up = touch(TouchAction.UP, 0, p(0, 30, 12))
        assertEquals(listOf(PointerAction.MOVE), m1.actions())
        assertTrue(same.isEmpty())
        assertEquals(SynthPointer(0, 30f, 12f), m2.single().pointers.single())
        assertEquals(listOf(PointerAction.UP), up.actions())
    }

    @Test
    fun twoFingersGoDownAndUpWithTheRightIndices() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        val pd = touch(TouchAction.POINTER_DOWN, 1, p(0, 10, 10), p(1, 200, 100)).single()
        assertEquals(PointerAction.POINTER_DOWN, pd.action)
        assertEquals(1, pd.actionIndex)
        assertEquals(2, pd.pointers.size)
        val mv = touch(TouchAction.MOVED, 0, p(0, 15, 10), p(1, 210, 100)).single()
        assertEquals(listOf(SynthPointer(0, 15f, 10f), SynthPointer(1, 210f, 100f)), mv.pointers)
        val pu = touch(TouchAction.POINTER_UP, 1, p(0, 15, 10), p(1, 210, 100)).single()
        assertEquals(PointerAction.POINTER_UP, pu.action)
        assertEquals(1, pu.actionIndex)
        assertEquals(2, pu.pointers.size)
        val up = touch(TouchAction.UP, 0, p(0, 15, 10)).single()
        assertEquals(PointerAction.UP, up.action)
        assertEquals(1, up.pointers.size)
    }

    @Test
    fun theFirstFingerCanLiftFirstAndCarIdsAreRemapped() {
        touch(TouchAction.DOWN, 0, p(7, 10, 10))
        touch(TouchAction.POINTER_DOWN, 1, p(7, 10, 10), p(42, 50, 50))
        val pu = touch(TouchAction.POINTER_UP, 0, p(7, 10, 10), p(42, 50, 50)).single()
        assertEquals(PointerAction.POINTER_UP, pu.action)
        assertEquals(0, pu.actionIndex)
        assertEquals(listOf(0, 1), pu.pointers.map { it.id })
        val up = touch(TouchAction.UP, 0, p(42, 55, 50)).single()
        assertEquals(PointerAction.UP, up.action)
        assertEquals(SynthPointer(1, 55f, 50f), up.pointers.single())
    }

    @Test
    fun aTouchThatStartsOutsideThePictureIsDroppedForItsWholeLife() {
        assertTrue(touch(TouchAction.DOWN, 0, p(0, 0, 0, outside = true)).isEmpty())
        assertTrue(touch(TouchAction.MOVED, 0, p(0, 10, 10)).isEmpty())
        assertTrue(touch(TouchAction.UP, 0, p(0, 10, 10)).isEmpty())
        assertEquals(1, seq.droppedOutside)
        assertFalse(seq.gestureOpen)
    }

    @Test
    fun aSecondFingerOutsideIsIgnoredButTheFirstStillWorks() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        assertTrue(touch(TouchAction.POINTER_DOWN, 1, p(0, 10, 10), p(1, 0, 0, outside = true)).isEmpty())
        assertTrue(touch(TouchAction.POINTER_UP, 1, p(0, 10, 10), p(1, 0, 0, outside = true)).isEmpty())
        assertEquals(listOf(PointerAction.UP), touch(TouchAction.UP, 0, p(0, 10, 10)).actions())
    }

    @Test
    fun cancelEndsAnOpenGestureAndTheLateUpIsIgnored() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        val c = seq.cancel().single()
        assertEquals(PointerAction.CANCEL, c.action)
        assertEquals(1, c.pointers.size)
        assertTrue(touch(TouchAction.UP, 0, p(0, 10, 10)).isEmpty())
        assertTrue(seq.cancel().isEmpty())
    }

    @Test
    fun aMissedUpIsCancelledBeforeTheNextDown() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        val out = touch(TouchAction.DOWN, 0, p(0, 40, 40))
        assertEquals(listOf(PointerAction.CANCEL, PointerAction.DOWN), out.actions())
        assertTrue(out[1].downTime > out[0].downTime)
    }

    @Test
    fun anUpThatLeavesFingersBehindCancelsThem() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        touch(TouchAction.POINTER_DOWN, 1, p(0, 10, 10), p(1, 20, 20))
        assertEquals(listOf(PointerAction.CANCEL), touch(TouchAction.UP, 0, p(0, 10, 10)).actions())
        assertFalse(seq.gestureOpen)
    }

    @Test
    fun eventTimesNeverGoBackwards() {
        touch(TouchAction.DOWN, 0, p(0, 10, 10))
        t -= 500
        val m = seq.onTouch(CarEvent.Touch(TouchAction.MOVED, 0, listOf(p(0, 11, 10)), 0)).single()
        assertTrue(m.eventTime >= m.downTime)
    }
}
