// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import android.os.SystemClock
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock

/**
 * The one clock `:vehicle` runs on in this app: `SystemClock.elapsedRealtime()` (CLOCK_BOOTTIME, ms since boot including
 * deep sleep). `:car` stamps every head-unit message on the same clock (`LinkSignals.RECEIPT_CLOCK`), so its receipt
 * times can be handed to the driving monitor, the signal store and the automation engine as they are. `:vehicle`'s own
 * `MonotonicClock` reads `System.nanoTime` (CLOCK_MONOTONIC), which stops in deep sleep: after the phone first sleeps the
 * two disagree, so it is not used anywhere on the car path.
 */
object ElapsedRealtimeClock : VehicleClock {
    override fun nowMs(): Long = SystemClock.elapsedRealtime()
}
