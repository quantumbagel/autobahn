// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/**
 * The car sensors the driving policy cares about, as the sensor channel offers them. Independent of any transport
 * type: the app maps what its link says onto these. [wire] is stable (JSON, logs, tests).
 */
enum class VehicleSensor(val wire: String) {
    GEAR("gear"),
    SPEED("speed"),
    PARKING_BRAKE("parking_brake"),
    DRIVING_STATUS("driving_status"),
    ;

    /** True for the two signals that make movement observable: speed and the head unit's driving-restricted status. */
    val showsMovement: Boolean get() = this == SPEED || this == DRIVING_STATUS
}

/** Why the car's sensor channel is no longer a source of evidence. Stable [wire] names; never renamed or reused. */
enum class SensorLossReason(val wire: String) {
    /** The head unit closed the sensor channel. */
    CHANNEL_CLOSED("channel_closed"),

    /** The head unit refused to open the sensor channel. */
    CHANNEL_REFUSED("channel_refused"),

    /** A sensor the app requires (the gear, say) had its start request rejected. */
    START_REJECTED("start_rejected"),

    /** A required sensor's start request was never answered. */
    START_UNANSWERED("start_unanswered"),
    ;

    /** A plain sentence for a person. */
    val sentence: String
        get() = when (this) {
            CHANNEL_CLOSED -> "Your car stopped sending sensor data."
            CHANNEL_REFUSED -> "Your car refused to share sensor data."
            START_REJECTED -> "Your car refused a request for sensor data."
            START_UNANSWERED -> "Your car didn't answer a request for sensor data."
        }
}

/**
 * A finer cause for a [SensorLossReason], for the cases the head unit's link reports that the four reasons do not name.
 * Pass it as `detailCode` to [DrivingMonitor.onSensorChannelLost] together with [nearestReason]; the reason keeps its
 * meaning, so code that switches over [SensorLossReason] is unaffected. Stable [wire] names; never renamed or reused.
 */
enum class SensorLossDetail(val wire: String, val nearestReason: SensorLossReason) {
    /** The head unit reported an error for the sensor (its own error message, not a refusal of our request). */
    HEAD_UNIT_ERROR_REPORTED("head_unit_error_reported", SensorLossReason.START_REJECTED),

    /** The request to open the sensor channel was never answered. */
    CHANNEL_OPEN_UNANSWERED("channel_open_unanswered", SensorLossReason.CHANNEL_REFUSED),
    ;

    /** A plain sentence for a person. */
    val sentence: String
        get() = when (this) {
            HEAD_UNIT_ERROR_REPORTED -> "Your car reported a sensor error."
            CHANNEL_OPEN_UNANSWERED -> "Your car never started sending sensor data."
        }
}
