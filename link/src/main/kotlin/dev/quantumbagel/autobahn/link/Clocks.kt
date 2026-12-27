// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link

import java.time.Instant

/**
 * Monotonic milliseconds for timeouts, keepalive and the timeline. Injected everywhere so tests run on virtual time
 * (`MonotonicClock { testScheduler.currentTime }`) and never sleep.
 */
fun interface MonotonicClock {
    fun nowMillis(): Long

    companion object {
        val SYSTEM: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000 }
    }
}

/** Wall-clock time, used only to judge certificate validity. */
fun interface WallClock {
    fun now(): Instant

    companion object {
        val SYSTEM: WallClock = WallClock { Instant.now() }
    }
}
