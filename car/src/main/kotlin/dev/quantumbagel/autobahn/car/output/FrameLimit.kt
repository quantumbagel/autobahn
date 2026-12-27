// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import androidx.compose.runtime.MonotonicFrameClock

/**
 * Which of the phone's display frames are used for a picture, so that a phone at 90 or 120 Hz does not draw the car
 * screen more often than the encoder takes it. Slots are kept on a fixed grid: with a rate that does not divide the
 * phone's, the average still comes out right. Pure.
 */
internal class FrameGate {
    private var last: Long? = null
    private var next = 0L

    /** Whether the frame at [nanos] is used at [fps]. Asked again for the same frame, the answer is the same. */
    fun due(nanos: Long, fps: Int): Boolean {
        val before = last
        if (nanos == before) return true
        val period = 1_000_000_000L / fps.coerceAtLeast(1)
        // Vsync times jitter a little; a frame that is this close to its slot belongs to it.
        val early = nanos < next - period / 8
        // A slot further off than one period belongs to a slower rate that is over.
        if (before != null && nanos > before && early && next - nanos <= period) return false
        // After a pause the grid starts again: missed slots are not made up for.
        val offGrid = before == null || nanos < before || nanos - next > period || next - nanos > period
        next = if (offGrid) nanos + period else next + period
        last = nanos
        return true
    }
}

/** The car screen's frame clock: [phone]'s, thinned out to [fps]. Compose recomposes and animates on it. */
internal class LimitedFrameClock(private val phone: MonotonicFrameClock, private val fps: () -> Int) : MonotonicFrameClock {
    private val gate = FrameGate()

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
        while (true) {
            // Boxed: what [onFrame] returns may itself be null.
            val used = phone.withFrameNanos { t -> if (gate.due(t, fps())) Used(onFrame(t)) else null }
            if (used != null) return used.value
        }
    }

    private class Used<R>(val value: R)
}
