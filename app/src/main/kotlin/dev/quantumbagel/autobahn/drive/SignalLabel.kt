// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.Signals

/** A signal in the interface's words; one from an extension brings its own ([given]). */
@Composable
internal fun signalLabel(id: SignalId, given: String): String = when (id) {
    Signals.SPEED -> stringResource(R.string.signal_speed)
    Signals.GEAR -> stringResource(R.string.signal_gear)
    Signals.PARKING_BRAKE -> stringResource(R.string.signal_parking_brake)
    Signals.FUEL_LEVEL -> stringResource(R.string.signal_fuel_level)
    Signals.FUEL_LOW -> stringResource(R.string.signal_fuel_low)
    Signals.FUEL_RANGE -> stringResource(R.string.signal_fuel_range)
    Signals.BATTERY_LEVEL -> stringResource(R.string.signal_battery_level)
    Signals.OUTSIDE_TEMP -> stringResource(R.string.signal_outside_temp)
    Signals.ODOMETER -> stringResource(R.string.trip_odometer)
    Signals.TRIP_DISTANCE -> stringResource(R.string.trip_distance)
    else -> given
}
