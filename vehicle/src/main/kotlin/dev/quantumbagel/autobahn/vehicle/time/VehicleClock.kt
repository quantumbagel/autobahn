// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.time

/**
 * The only source of "now" in `:vehicle`. Everything that ages (signal freshness, dwell, cooldown) reads it, so tests
 * and replays run on a [ManualClock] and never sleep.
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

/** A clock that moves only when told to, and never backwards. For tests, replays and simulated drives. */
class ManualClock(startMs: Long = 0L) : VehicleClock {
    @Volatile
    private var now: Long = startMs

    override fun nowMs(): Long = now

    /** Moves to [ms], which must not be earlier than now. */
    fun set(ms: Long) {
        require(ms >= now) { "a clock does not go backwards: $ms < $now" }
        now = ms
    }

    fun advance(deltaMs: Long) {
        require(deltaMs >= 0) { "deltaMs must not be negative, was $deltaMs" }
        now += deltaMs
    }
}
