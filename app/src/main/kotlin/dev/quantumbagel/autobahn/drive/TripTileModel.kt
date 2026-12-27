// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import java.util.Locale

/**
 * What the trip tile shows: the car's trip distance (large) and odometer, each with source and age or an explicit
 * unknown, and how long the current car session has lasted ([elapsedMs], null with no car). The elapsed time is
 * counted by Autobahn from when the link came up, because no car signal carries a trip time.
 */
data class TripTileModel(
    val connection: CarConnection,
    val simulatedSession: Boolean,
    val distance: ReadingLine,
    val odometer: ReadingLine,
    val elapsedMs: Long?,
) {
    companion object {
        fun from(frame: VehicleFrame, units: Units = Units(UnitSystem.METRIC, Locale.getDefault())): TripTileModel {
            val view = frame.view
            val connection = when (view.link) {
                LinkState.NoCar -> CarConnection.NONE
                is LinkState.Connected -> CarConnection.CONNECTED
                is LinkState.Lost -> CarConnection.LOST
            }
            return TripTileModel(
                connection = connection,
                simulatedSession = frame.simulated,
                distance = VehicleTileModel.line(view, Signals.TRIP_DISTANCE, units),
                odometer = VehicleTileModel.line(view, Signals.ODOMETER, units),
                elapsedMs = frame.sessionSinceMs?.let { (view.atMs - it).coerceAtLeast(0) },
            )
        }

        /** [ms] as whole hours and minutes (rounded down), for "1 h 05 min". */
        fun hoursMinutes(ms: Long): Pair<Long, Long> {
            val minutes = ms.coerceAtLeast(0) / 60_000
            return minutes / 60 to minutes % 60
        }
    }
}
