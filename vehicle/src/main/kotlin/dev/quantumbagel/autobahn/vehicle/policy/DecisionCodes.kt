// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

/**
 * A stable code for each way the driving policy can come out. Codes are what a UI, an assistant tool or a log keys
 * on; the sentences ([DrivingDecision.summary], [Permission.Denied.userMessage]) may be reworded between releases,
 * the codes and their [wire] names may not. New codes may be added; existing ones are never renamed or reused.
 *
 * @param wire the lower-case snake-case name to put in JSON, logs and tests.
 * @param restricted true when the decision restricts Park-only capabilities (everything except Park and off trip).
 */
enum class DecisionCode(val wire: String, val restricted: Boolean) {
    /** A trusted source reports gear Park, and nothing fresh says otherwise. */
    VERIFIED_PARK_GEAR("verified_park_gear", false),

    /** The car reports no gear; a trusted parking brake is on and a trusted speed is fresh and zero. */
    VERIFIED_PARK_BRAKE("verified_park_brake", false),

    /** There is no car session: the app is used on a phone or tablet. */
    OFF_TRIP("off_trip", false),

    /** Fresh speed above zero. */
    DRIVING_SPEED("driving_speed", true),

    /** The head unit's driving-restricted flag is on. */
    DRIVING_CAR_RESTRICTS("driving_car_restricts", true),

    /** A fresh gear other than Park. */
    DRIVING_GEAR_NOT_PARK("driving_gear_not_park", true),

    /** The car link dropped and the car surface has not been released. */
    UNKNOWN_LINK_LOST("unknown_link_lost", true),

    /** No usable speed, gear, brake or restriction reading: a sensor gap. */
    UNKNOWN_NO_FRESH_DATA("unknown_no_fresh_data", true),

    /** Speed is zero but nothing proves Park: stopped is not parked. */
    UNKNOWN_ZERO_SPEED_ONLY("unknown_zero_speed_only", true),

    /** There is fresh data, but none of it is trusted, positive evidence of Park. */
    UNKNOWN_NO_TRUSTED_PARK_EVIDENCE("unknown_no_trusted_park_evidence", true),

    /** The car's sensor channel was closed, refused or went unanswered: nothing it said before counts, and motion cannot be seen. */
    UNKNOWN_SENSORS_LOST("unknown_sensors_lost", true),
}

/** The stable [DecisionCode] of this decision. */
val DrivingDecision.code: DecisionCode
    get() = when (this) {
        is DrivingDecision.VerifiedPark -> when (basis) {
            ParkBasis.TRUSTED_GEAR_PARK -> DecisionCode.VERIFIED_PARK_GEAR
            ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED -> DecisionCode.VERIFIED_PARK_BRAKE
        }

        DrivingDecision.OffTrip -> DecisionCode.OFF_TRIP
        is DrivingDecision.Driving -> when (reason) {
            DrivingReason.SPEED_ABOVE_ZERO -> DecisionCode.DRIVING_SPEED
            DrivingReason.CAR_RESTRICTS -> DecisionCode.DRIVING_CAR_RESTRICTS
            DrivingReason.GEAR_NOT_PARK -> DecisionCode.DRIVING_GEAR_NOT_PARK
        }

        is DrivingDecision.Unknown -> when (cause) {
            UnknownCause.LINK_LOST -> DecisionCode.UNKNOWN_LINK_LOST
            UnknownCause.NO_FRESH_DATA -> DecisionCode.UNKNOWN_NO_FRESH_DATA
            UnknownCause.ZERO_SPEED_ONLY -> DecisionCode.UNKNOWN_ZERO_SPEED_ONLY
            UnknownCause.NO_TRUSTED_PARK_EVIDENCE -> DecisionCode.UNKNOWN_NO_TRUSTED_PARK_EVIDENCE
            UnknownCause.SENSORS_LOST -> DecisionCode.UNKNOWN_SENSORS_LOST
        }
    }

/** What the capability is called to a person ("Editing your layout"), for the start of a sentence. */
val Capability.label: String
    get() = when (this) {
        Capability.GLANCEABLE_TILES -> "Tiles"
        Capability.MEDIA_TRANSPORT -> "Media controls"
        Capability.DETAILED_LAYOUT_EDITING -> "Editing your layout"
        Capability.ARBITRARY_APP_INTERACTION -> "Using apps"
        Capability.TEXT_ENTRY -> "Typing"
        Capability.DISTRACTING_TILES -> "This content"
        Capability.AUTOMATION_EDITING -> "Changing automations"
    }

/**
 * One sentence for a driver about when this capability is available, independent of the current decision, for
 * example "Edit your layout any time.". Plain language, never an enum name.
 */
val Capability.availability: String
    get() = when (this) {
        Capability.GLANCEABLE_TILES -> "Tiles always show."
        Capability.MEDIA_TRANSPORT -> "Media controls always work."
        Capability.DETAILED_LAYOUT_EDITING -> "Edit your layout any time."
        Capability.ARBITRARY_APP_INTERACTION -> "Use apps any time."
        Capability.TEXT_ENTRY -> "Type any time."
        Capability.DISTRACTING_TILES -> "This always shows."
        Capability.AUTOMATION_EDITING -> "Change automations any time."
    }

/**
 * The status of this decision as a short phrase, for tiles and pages: "Driving", "Parked", "Can't confirm Park",
 * "No car connected", with at most one short reason after it ("Can't confirm Park. Speed is zero."). Unknown never
 * reads as parked or as moving. Branch on the [DecisionCode], not on this text.
 */
val DecisionCode.sentence: String
    get() = when (this) {
        DecisionCode.VERIFIED_PARK_GEAR -> "Parked"
        DecisionCode.VERIFIED_PARK_BRAKE -> "Parked. Parking brake on."
        DecisionCode.OFF_TRIP -> "No car connected"
        DecisionCode.DRIVING_SPEED -> "Driving"
        DecisionCode.DRIVING_CAR_RESTRICTS -> "Driving. Restricted by your car."
        DecisionCode.DRIVING_GEAR_NOT_PARK -> "Driving. Not in Park."
        DecisionCode.UNKNOWN_LINK_LOST -> "Can't confirm Park. Connection lost."
        DecisionCode.UNKNOWN_NO_FRESH_DATA -> "Can't confirm Park. No recent car data."
        DecisionCode.UNKNOWN_ZERO_SPEED_ONLY -> "Can't confirm Park. Speed is zero."
        DecisionCode.UNKNOWN_NO_TRUSTED_PARK_EVIDENCE -> "Can't confirm Park yet"
        DecisionCode.UNKNOWN_SENSORS_LOST -> "Can't confirm Park. Your car stopped sending data."
    }

/** [DecisionCode.sentence] of this decision. */
val DrivingDecision.sentence: String get() = code.sentence

/** Why this decision restricts things, as a clause that follows "because" ("the car is moving"). Plain language. */
val DecisionCode.becauseClause: String
    get() = when (this) {
        DecisionCode.VERIFIED_PARK_GEAR, DecisionCode.VERIFIED_PARK_BRAKE -> "the car is in Park"
        DecisionCode.OFF_TRIP -> "no car is connected"
        DecisionCode.DRIVING_SPEED -> "the car is moving"
        DecisionCode.DRIVING_CAR_RESTRICTS -> "your car has turned on its restrictions"
        DecisionCode.DRIVING_GEAR_NOT_PARK -> "the car isn't in Park"
        DecisionCode.UNKNOWN_LINK_LOST -> "the connection to the car was lost"
        DecisionCode.UNKNOWN_NO_FRESH_DATA -> "the car isn't sending data"
        DecisionCode.UNKNOWN_ZERO_SPEED_ONLY -> "the car has stopped but Park can't be confirmed"
        DecisionCode.UNKNOWN_NO_TRUSTED_PARK_EVIDENCE -> "Park can't be confirmed"
        DecisionCode.UNKNOWN_SENSORS_LOST -> "the car stopped sending data"
    }

/** When the capability is permitted under the current decision ("You can edit your layout."). */
private val Capability.allowedNow: String
    get() = when (this) {
        Capability.DETAILED_LAYOUT_EDITING -> "You can edit your layout."
        Capability.ARBITRARY_APP_INTERACTION -> "You can use apps."
        Capability.TEXT_ENTRY -> "You can type."
        Capability.DISTRACTING_TILES -> "You can see this."
        Capability.AUTOMATION_EDITING -> "You can change automations."
        Capability.GLANCEABLE_TILES, Capability.MEDIA_TRANSPORT -> availability
    }

/** A short sentence for a person about [capability]. Driving state never refuses one, so it always says "you can". */
@Suppress("UnusedReceiverParameter")
fun DrivingDecision.userMessage(capability: Capability): String = capability.allowedNow
