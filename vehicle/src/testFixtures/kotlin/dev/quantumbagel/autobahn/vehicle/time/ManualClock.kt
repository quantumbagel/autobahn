// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.time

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
