// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.time

/**
 * The only source of "now" in `:vehicle`. Everything that ages (signal freshness, dwell, cooldown) reads it, so tests
 * and replays run on a `ManualClock` and never sleep.
 *
 * The value is milliseconds on one monotonic timeline. Production code passes [MonotonicClock]; the timeline is only
 * comparable within one process, which is why nothing in `:vehicle` persists a signal sample.
 */
fun interface VehicleClock {
    fun nowMs(): Long
}

/** The JVM's monotonic clock (`System.nanoTime`), in milliseconds. Stateless. */
object MonotonicClock : VehicleClock {
    override fun nowMs(): Long = System.nanoTime() / 1_000_000L
}
