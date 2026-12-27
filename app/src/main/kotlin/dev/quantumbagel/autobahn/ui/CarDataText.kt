// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.drive.CarDataLine
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode

/**
 * One [CarDataLine] in plain words (the Car page and the vehicle tile). `:vehicle`'s full sentences stay on the Car
 * page under Connection details.
 */
@Composable
fun carDataText(line: CarDataLine): String = when (line) {
    // `:vehicle`'s sentence says what the car did (with the finer cause when there is one); ours says what follows.
    is CarDataLine.SensorsLost -> stringResource(R.string.car_data_lost, line.sentence)
    is CarDataLine.HoldEnded -> stringResource(holdText(line.code))

    CarDataLine.MovementNotObservable -> stringResource(R.string.car_data_no_movement)
    CarDataLine.NoDataYet -> stringResource(R.string.car_data_none_yet)
    is CarDataLine.Quiet -> stringResource(R.string.car_data_quiet, ageText(line.ageMs))
    is CarDataLine.LastData -> stringResource(R.string.car_data_last, ageText(line.ageMs))
}

/** An age as people say it: seconds under a minute, minutes under an hour, else hours. */
@Composable
fun ageText(ms: Long): String = when {
    ms < 60_000 -> stringResource(R.string.age_seconds, (ms / 1_000).toInt())
    ms < 3_600_000 -> stringResource(R.string.age_minutes, (ms / 60_000).toInt())
    else -> stringResource(R.string.age_hours, (ms / 3_600_000).toInt())
}

/** Why Park is or is not being kept, in a few words; `:vehicle`'s full sentence is under Connection details. */
internal fun holdText(code: GearHoldCode): Int = when (code) {
    GearHoldCode.FRESH -> R.string.gear_hold_fresh
    GearHoldCode.HELD -> R.string.gear_hold_held
    GearHoldCode.NO_PARK_REPORT -> R.string.gear_hold_no_park
    GearHoldCode.NOT_HELD_PERIODIC -> R.string.gear_hold_periodic
    GearHoldCode.NOT_HELD_LINK_INTERRUPTED -> R.string.gear_hold_link_interrupted
    GearHoldCode.NOT_HELD_LINK_SILENT -> R.string.gear_hold_link_silent
    GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS -> R.string.gear_hold_no_liveness
    GearHoldCode.NOT_HELD_CONTRARY_EVIDENCE -> R.string.gear_hold_contrary
    GearHoldCode.NOT_HELD_SENSORS_LOST -> R.string.gear_hold_sensors_lost
    GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL -> R.string.gear_hold_no_movement_signal
    // No longer produced (became the movement-data limit); worded as that.
    GearHoldCode.NOT_HELD_CAR_DATA_QUIET, GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE -> R.string.gear_hold_movement_data_stale
    GearHoldCode.NOT_HELD_MOVEMENT_LOST -> R.string.gear_hold_movement_lost
    GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED -> R.string.gear_hold_gear_not_reestablished
    GearHoldCode.NOT_HELD_MOVED_SINCE_PARK -> R.string.gear_hold_moved_since_park
}
