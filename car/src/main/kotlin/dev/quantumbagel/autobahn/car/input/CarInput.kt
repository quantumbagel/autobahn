// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.annotation.MainThread
import dev.quantumbagel.autobahn.car.CarScrollTiming
import dev.quantumbagel.autobahn.car.ScrollCapture
import dev.quantumbagel.autobahn.car.output.CarScreen
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark

data class InputStats(
    val touchReports: Long = 0,
    val eventsDispatched: Long = 0,
    val eventsConsumed: Long = 0,
    val tapsConsumed: Long = 0,
    val droppedOutside: Int = 0,
    val droppedNoScreen: Long = 0,
    val cancels: Long = 0,
)

/**
 * Car touches into **our own** view hierarchy: each synthesized `MotionEvent` is passed to the car presentation's
 * `decorView.dispatchTouchEvent`, exactly as Android would deliver a touch to that window. No system input injection
 * and no permission are involved, because the views belong to this process. "First working tap" is marked only when a
 * gesture whose DOWN some view consumed ends with an UP.
 */
class CarInput(private val timeline: LinkTimeline, private val screen: () -> CarScreen?) {
    private val sequencer = TouchSequencer { SystemClock.uptimeMillis() }
    private var downConsumed = false
    private var stats = InputStats()

    fun stats(): InputStats = stats.copy(droppedOutside = sequencer.droppedOutside)

    @MainThread
    fun onTouch(touch: CarEvent.Touch) = onTouch(touch, null, 0L)

    @MainThread
    internal fun onTouch(touch: CarEvent.Touch, timing: ScrollCapture?, receivedNs: Long) {
        timing?.onMain(receivedNs)
        stats = stats.copy(touchReports = stats.touchReports + 1)
        val outsideBefore = sequencer.droppedOutside
        val events = sequencer.onTouch(touch)
        val s = screen()?.takeIf { it.isShowing }
        val origin = s?.contentOrigin()
        timing?.sequenced(sequencer.droppedOutside != outsideBefore, events.size, origin != null)
        if (s == null || origin == null) {
            if (events.isNotEmpty()) stats = stats.copy(droppedNoScreen = stats.droppedNoScreen + events.size)
            sequencer.cancel()
            downConsumed = false
            return
        }
        events.forEach { dispatch(s, origin, it, timing, receivedNs) }
        s.touched()
    }

    /** Focus lost, detach or stop: an open gesture is cancelled so no view keeps a pressed state. */
    @MainThread
    fun cancel() {
        val events = sequencer.cancel()
        val s = screen()?.takeIf { it.isShowing }
        val origin = s?.contentOrigin()
        val timing = CarScrollTiming.active
        timing?.boundary()
        // First: a view that throws on the cancel must not leave the gesture marked as open.
        downConsumed = false
        if (s != null && origin != null) events.forEach { dispatch(s, origin, it, timing, 0L) }
    }

    private fun dispatch(s: CarScreen, origin: Pair<Int, Int>, e: PointerEvent, timing: ScrollCapture?, receivedNs: Long) {
        val ev = toMotionEvent(e, origin.first.toFloat(), origin.second.toFloat())
        val startNs = timing?.nowNs() ?: 0L
        val consumed = try {
            s.dispatch(ev).also { timing?.dispatched(receivedNs, startNs, e.action, it) }
        } finally {
            ev.recycle()
        }
        stats = stats.copy(
            eventsDispatched = stats.eventsDispatched + 1,
            eventsConsumed = stats.eventsConsumed + if (consumed) 1 else 0,
            cancels = stats.cancels + if (e.action == PointerAction.CANCEL) 1 else 0,
        )
        when (e.action) {
            PointerAction.DOWN -> downConsumed = consumed
            PointerAction.UP -> {
                if (downConsumed) {
                    stats = stats.copy(tapsConsumed = stats.tapsConsumed + 1)
                    timeline.mark(Mark.FIRST_WORKING_TAP)
                }
                downConsumed = false
            }

            PointerAction.CANCEL -> downConsumed = false
        }
    }

    companion object {
        fun toMotionEvent(e: PointerEvent, offsetX: Float, offsetY: Float): MotionEvent {
            val n = e.pointers.size
            val props = Array(n) { i ->
                MotionEvent.PointerProperties().apply {
                    id = e.pointers[i].id
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(n) { i ->
                MotionEvent.PointerCoords().apply {
                    x = e.pointers[i].x + offsetX
                    y = e.pointers[i].y + offsetY
                    pressure = 1f
                    size = 1f
                }
            }
            val action = e.action or (e.actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            return MotionEvent.obtain(
                e.downTime, e.eventTime, action, n, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
        }
    }
}
