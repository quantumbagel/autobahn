// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope

/** One finger on a pane at one moment, in the pane's pixels. [fresh]: it has just come down. */
internal data class Finger(val id: Long, val x: Float, val y: Float, val pressure: Float, val down: Boolean, val fresh: Boolean = false)

/**
 * The fingers on one pane, as the touches its app gets. Every pane counts its own: the first finger on it is a touch-down for its app,
 * whatever other fingers do elsewhere, and none of those is ever reported to it. Pure.
 */
internal class PaneFingers {
    /** [action] as in `MotionEvent.getAction`; [ids] are the app's numbers for the [fingers]. */
    class Touch(val action: Int, val downTime: Long, val ids: IntArray, val fingers: List<Finger>)

    private val held = ArrayList<Pair<Int, Finger>>()
    private var downTime = 0L

    /** What the app is told of [now], the fingers that are on this pane or have just left it. */
    fun next(now: List<Finger>, time: Long): List<Touch> {
        val out = ArrayList<Touch>()
        var moved = false
        for (i in held.indices) {
            val at = now.firstOrNull { it.id == held[i].second.id } ?: continue
            moved = moved || at.x != held[i].second.x || at.y != held[i].second.y
            held[i] = held[i].first to at
        }
        while (true) {
            val i = held.indexOfFirst { !it.second.down }
            if (i < 0) break
            out += touch(if (held.size == 1) MotionEvent.ACTION_UP else pointer(MotionEvent.ACTION_POINTER_UP, i))
            held.removeAt(i)
        }
        for (finger in now) if (finger.fresh && finger.down && held.none { it.second.id == finger.id }) {
            if (held.isEmpty()) downTime = time
            held += generateSequence(0) { it + 1 }.first { n -> held.none { it.first == n } } to finger
            out += touch(if (held.size == 1) MotionEvent.ACTION_DOWN else pointer(MotionEvent.ACTION_POINTER_DOWN, held.lastIndex))
        }
        if (out.isEmpty() && moved && held.isNotEmpty()) out += touch(MotionEvent.ACTION_MOVE)
        return out
    }

    /** Something else took the gesture. Its fingers are nobody's until they come down again. Null when there was none. */
    fun cancel(): Touch? {
        if (held.isEmpty()) return null
        return touch(MotionEvent.ACTION_CANCEL).also { held.clear() }
    }

    private fun pointer(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    private fun touch(action: Int) = Touch(action, downTime, IntArray(held.size) { held[it].first }, held.map { it.second })
}

/**
 * Hands the fingers on a pane to its [view]. Compose would give every embedded view the whole event, with the fingers on other panes in it,
 * so only one app could be touched at a time. This comes before Compose's own handler, which leaves alone what has been consumed.
 */
internal suspend fun PointerInputScope.touches(view: () -> View?) = awaitPointerEventScope {
    val fingers = PaneFingers()
    fun send(touch: PaneFingers.Touch, time: Long) {
        val properties = Array(touch.ids.size) { i ->
            MotionEvent.PointerProperties().apply {
                id = touch.ids[i]
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(touch.ids.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = touch.fingers[i].x
                y = touch.fingers[i].y
                pressure = touch.fingers[i].pressure
                size = FINGER_SIZE
            }
        }
        val event = MotionEvent.obtain(
            touch.downTime, time, touch.action, touch.ids.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        view()?.dispatchTouchEvent(event)
        event.recycle()
    }
    try {
        while (true) {
            val changes = awaitPointerEvent(PointerEventPass.Initial).changes
            // A mouse that only hovers.
            if (changes.none { it.pressed || it.previousPressed }) continue
            val time = changes.maxOf { it.uptimeMillis }
            if (changes.any { it.isConsumed }) {
                fingers.cancel()?.let { send(it, time) }
                continue
            }
            fingers.next(
                changes.map { Finger(it.id.value, it.position.x, it.position.y, it.pressure, it.pressed, fresh = it.pressed && !it.previousPressed) }, time,
            ).forEach { send(it, time) }
            changes.forEach { it.consume() }
        }
    } finally {
        fingers.cancel()?.let { send(it, android.os.SystemClock.uptimeMillis()) }
    }
}

/** Compose doesn't say how much of a finger touches. */
private const val FINGER_SIZE = 0.05f
