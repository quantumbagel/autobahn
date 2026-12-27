// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.input

import dev.quantumbagel.autobahn.link.message.TouchAction
import dev.quantumbagel.autobahn.link.session.CarEvent

/** `MotionEvent` action values (identical to the platform constants; a unit test pins them). */
object PointerAction {
    const val DOWN: Int = 0
    const val UP: Int = 1
    const val MOVE: Int = 2
    const val CANCEL: Int = 3
    const val POINTER_DOWN: Int = 5
    const val POINTER_UP: Int = 6
}

/** A pointer in UI pixels with a small, stable id suitable for `MotionEvent`. */
data class SynthPointer(val id: Int, val x: Float, val y: Float)

/** One event to dispatch. [actionIndex] names the pointer for POINTER_DOWN/POINTER_UP. */
data class PointerEvent(
    val action: Int,
    val actionIndex: Int,
    val pointers: List<SynthPointer>,
    val downTime: Long,
    val eventTime: Long,
)

/**
 * Turns car touch reports (already mapped to UI pixels by `:link`) into a consistent pointer sequence for our own views:
 *
 * - The first finger down inside the picture starts a gesture (DOWN); later fingers are POINTER_DOWN with the right
 *   index; lifting is POINTER_UP, and the last one UP. Car pointer ids are remapped to the lowest free small id.
 * - A finger that goes down outside the picture is ignored for its whole life; a tracked finger that slides outside keeps
 *   its (clamped) position, as on a phone screen.
 * - Inconsistent input never leaves a stuck gesture: a DOWN while a gesture is open first cancels it, and an UP that
 *   leaves fingers behind cancels them. [cancel] (focus lost, detach, stop) emits CANCEL for an open gesture.
 * - Times come from a monotonic clock in the platform's uptime base and never go backwards; car timestamps are not used
 *   (their unit is not established).
 */
class TouchSequencer(private val now: () -> Long) {
    private data class Tracked(val carId: Int, val id: Int, var x: Float, var y: Float)

    private val tracked = ArrayList<Tracked>()
    private val ignored = HashSet<Int>()
    private var downTime = 0L
    private var lastTime = 0L

    var droppedOutside: Int = 0
        private set

    val gestureOpen: Boolean get() = tracked.isNotEmpty()

    private fun time(): Long {
        val t = maxOf(now(), lastTime)
        lastTime = t
        return t
    }

    private fun pointers() = tracked.map { SynthPointer(it.id, it.x, it.y) }

    private fun event(action: Int, index: Int, t: Long) = PointerEvent(action, index, pointers(), downTime, t)

    private fun update(touch: CarEvent.Touch) {
        for (p in touch.pointers) {
            tracked.firstOrNull { it.carId == p.pointerId }?.let {
                it.x = p.uiX.toFloat()
                it.y = p.uiY.toFloat()
            }
        }
    }

    private fun freeId(): Int {
        var id = 0
        while (tracked.any { it.id == id }) id++
        return id
    }

    fun onTouch(touch: CarEvent.Touch): List<PointerEvent> {
        val out = ArrayList<PointerEvent>(2)
        val acting = touch.pointers.getOrNull(touch.actionIndex) ?: touch.pointers.firstOrNull() ?: return out
        when (touch.action) {
            TouchAction.DOWN, TouchAction.POINTER_DOWN -> {
                if (touch.action == TouchAction.DOWN) {
                    out += cancel()
                    ignored.clear()
                }
                if (acting.outside) {
                    ignored += acting.pointerId
                    droppedOutside++
                    return out
                }
                if (tracked.any { it.carId == acting.pointerId }) return out
                val t = time()
                update(touch)
                val starting = tracked.isEmpty()
                if (starting) downTime = t
                tracked += Tracked(acting.pointerId, freeId(), acting.uiX.toFloat(), acting.uiY.toFloat())
                out += if (starting) event(PointerAction.DOWN, 0, t)
                else event(PointerAction.POINTER_DOWN, tracked.lastIndex, t)
            }

            TouchAction.MOVED -> {
                if (tracked.isEmpty()) return out
                val before = pointers()
                update(touch)
                if (pointers() != before) out += event(PointerAction.MOVE, 0, time())
            }

            TouchAction.POINTER_UP -> {
                val i = tracked.indexOfFirst { it.carId == acting.pointerId }
                if (i < 0) {
                    ignored -= acting.pointerId
                    return out
                }
                update(touch)
                val t = time()
                if (tracked.size == 1) {
                    out += event(PointerAction.UP, 0, t)
                    tracked.clear()
                } else {
                    out += event(PointerAction.POINTER_UP, i, t)
                    tracked.removeAt(i)
                }
            }

            TouchAction.UP -> {
                val i = tracked.indexOfFirst { it.carId == acting.pointerId }
                if (i >= 0 && tracked.size == 1) {
                    update(touch)
                    out += event(PointerAction.UP, 0, time())
                    tracked.clear()
                } else {
                    out += cancel()
                }
                ignored.clear()
            }
        }
        return out
    }

    /** Cancels an open gesture (focus lost, detach, stop). Empty when nothing is open. */
    fun cancel(): List<PointerEvent> {
        if (tracked.isEmpty()) return emptyList()
        val e = event(PointerAction.CANCEL, 0, time())
        tracked.clear()
        return listOf(e)
    }
}
