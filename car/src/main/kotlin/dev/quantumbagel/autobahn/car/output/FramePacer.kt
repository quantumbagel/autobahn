// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

/**
 * One clock for a run of moving pictures, owned by the codec pump. The codec can return a batch after a
 * scheduler or acknowledgement stall. Space early pictures out without adding a second queue or changing PTS.
 * All times below are microseconds. The encoder and the sender need not share an epoch.
 */
internal class FramePacer(fps: Int) {
    private val period = 1_000_000L / fps
    private var lastPts: Long? = null
    private var earliest = 0L
    private var deadline = 0L
    private var lastSent = 0L

    fun reset() {
        lastPts = null
    }

    fun waitMicros(pts: Long, now: Long): Long {
        val previous = lastPts
        lastPts = pts
        if (previous == null || pts <= previous || pts - previous > period * 2) {
            // First frame, new timestamp epoch or a newly active screen: no startup or idle penalty.
            earliest = now
            deadline = now
            return 0
        }
        // Follow the lowest observed encode latency. One 60 Hz refresh of slack absorbs the
        // alternating short/long intervals of a 120 Hz source. Never keep adding delay after stalls.
        earliest = minOf(now, earliest + (pts - previous))
        val latest = earliest + minOf(period, 1_000_000L / 60)
        // Use absolute slots, not a fixed sleep after each write. Recover mild lateness at up to 4/3 rate.
        deadline = minOf(latest, maxOf(deadline + period, lastSent + period * 3 / 4))
        return (deadline - now).coerceAtLeast(0)
    }

    fun sent(now: Long) {
        lastSent = now
    }
}
