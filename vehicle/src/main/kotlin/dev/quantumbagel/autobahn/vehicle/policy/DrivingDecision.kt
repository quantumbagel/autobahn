// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/** What the positive evidence for Park was. */
enum class ParkBasis {
    /** A fresh gear reading of Park from a trusted source. */
    TRUSTED_GEAR_PARK,

    /** The car reports no gear at all; a trusted parking brake is on and a trusted speed is fresh and zero. */
    TRUSTED_BRAKE_AND_ZERO_SPEED,
}

/** Fresh evidence that the car is in use. */
enum class DrivingReason {
    SPEED_ABOVE_ZERO,
    CAR_RESTRICTS,
    GEAR_NOT_PARK,
}

/** Why there is neither proof of Park nor proof of driving. Treated as driving for every restriction. */
enum class UnknownCause {
    /** The link dropped but the car surface is still ours. Never Park, whatever the last samples said. */
    LINK_LOST,

    /** None of speed, gear, parking brake or the head unit's restriction flag has a usable reading: a sensor gap. */
    NO_FRESH_DATA,

    /** Speed is fresh and zero, but nothing proves Park (a stop at a light, or a car that sends no gear). */
    ZERO_SPEED_ONLY,

    /** There is fresh data, but none of it is positive, trusted evidence of Park. */
    NO_TRUSTED_PARK_EVIDENCE,

    /**
     * The car's sensor channel was closed, refused or stopped answering (see [DrivingMonitor.onSensorChannelLost]): what
     * the car said before is no longer evidence, and nothing it says next can be seen until the channel is back.
     */
    SENSORS_LOST,
}

/**
 * The driving policy's verdict. [restricted] is the one thing most callers need: it is false only for [VerifiedPark]
 * and [OffTrip], so [Unknown] is treated as [Driving] for every restriction.
 */
sealed interface DrivingDecision {
    /** True when driving restrictions apply. */
    val restricted: Boolean

    /**
     * The detailed reason, for logs, developer pages and tool results that want the evidence. People see the short
     * status phrase `sentence` (`DecisionCodes.kt`) instead.
     */
    val summary: String

    /** A connected car with fresh, trusted, positive evidence of Park and no fresh contrary evidence. */
    data class VerifiedPark(val basis: ParkBasis) : DrivingDecision {
        override val restricted: Boolean get() = false
        override val summary: String
            get() = when (basis) {
                ParkBasis.TRUSTED_GEAR_PARK -> "verified Park: a trusted source reports gear Park"
                ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED -> "verified Park: no gear is reported, the parking brake is on and speed is zero"
            }
    }

    /** There is positively no car session: the app is used locally on a phone or tablet. */
    data object OffTrip : DrivingDecision {
        override val restricted: Boolean get() = false
        override val summary: String get() = "off trip: no car session"
    }

    /** Fresh evidence the car is in use. */
    data class Driving(val reason: DrivingReason) : DrivingDecision {
        override val restricted: Boolean get() = true
        override val summary: String
            get() = when (reason) {
                DrivingReason.SPEED_ABOVE_ZERO -> "driving: speed is above zero"
                DrivingReason.CAR_RESTRICTS -> "driving: the head unit says driving restrictions apply"
                DrivingReason.GEAR_NOT_PARK -> "driving: the gear is not Park"
            }
    }

    /** No proof either way. Restricted exactly like [Driving]. */
    data class Unknown(val cause: UnknownCause) : DrivingDecision {
        override val restricted: Boolean get() = true
        override val summary: String
            get() = when (cause) {
                UnknownCause.LINK_LOST -> "unknown: the car link dropped and the car surface has not been released"
                UnknownCause.NO_FRESH_DATA -> "unknown: no fresh speed, gear, brake or restriction data (sensor gap)"
                UnknownCause.ZERO_SPEED_ONLY -> "unknown: speed is zero but nothing proves Park (stopped is not parked)"
                UnknownCause.NO_TRUSTED_PARK_EVIDENCE -> "unknown: no trusted, fresh evidence of Park"
                UnknownCause.SENSORS_LOST -> "unknown: the car's sensor channel was lost, so movement cannot be seen"
            }
    }
}
