// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DecisionCode
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.code

/**
 * A stable code for each [Reason] in an explanation. Branch, log and translate on these; the sentences
 * ([Reason.text]) may be reworded. Codes and [wire] names are never renamed or reused; new ones may be added.
 *
 * Run outcomes have stable names too: [HoldReason] (why a firing did not run), [RunStatus] and [Outcome] are
 * persisted or exposed by name and follow the same rule.
 */
enum class ReasonCode(val wire: String) {
    /** Never approved, or edited since it was approved. */
    UNAPPROVED("unapproved"),

    /** Paused by a person; not watching its trigger. */
    PAUSED("paused"),

    /** There is no car session to watch. */
    NO_CAR_SESSION("no_car_session"),

    /** Not armed: the last known state is "no session". */
    NOT_ARMED_NO_SESSION("not_armed_no_session"),

    /** Not armed: driving has not been seen in this session since the rule last fired. */
    NOT_ARMED_DRIVING_NOT_OBSERVED("not_armed_driving_not_observed"),

    /** Not armed: verified Park has not been seen in this session since the rule last fired. */
    NOT_ARMED_PARK_NOT_OBSERVED("not_armed_park_not_observed"),

    /** Not armed: the signal has not been seen on the other side of the threshold in this session. */
    NOT_ARMED_OTHER_SIDE_NOT_OBSERVED("not_armed_other_side_not_observed"),

    /** Not armed: it already fired and re-arms only when the opposite state is observed. */
    ALREADY_FIRED("already_fired"),

    /** Armed, waiting for the trigger's edge. */
    ARMED("armed"),

    /** The edge's evidence started but has not yet persisted for the dwell. */
    DWELL_PENDING("dwell_pending"),

    /** The driving policy has no proof either way (sensor gap, stopped, link lost); see [Reason.decisionCode]. */
    SIGNAL_UNKNOWN("signal_unknown"),

    /** The rule has Park-only actions and the car is not in verified Park right now. */
    POLICY_RESTRICTED("policy_restricted"),

    /** A condition is false. */
    CONDITION_FALSE("condition_false"),

    /** A condition could not be decided because a reading is unknown or stale. */
    CONDITION_UNKNOWN("condition_unknown"),

    /** The cooldown after the last run has not elapsed. */
    COOLDOWN_ACTIVE("cooldown_active"),

    /** A once-per-trip rule already ran in this car session. */
    ALREADY_RAN_THIS_TRIP("already_ran_this_trip"),
}

/** The stable [ReasonCode] of this reason. */
val Reason.code: ReasonCode
    get() = when (this) {
        Reason.Unapproved -> ReasonCode.UNAPPROVED
        Reason.Paused -> ReasonCode.PAUSED
        Reason.NoCarSession -> ReasonCode.NO_CAR_SESSION
        is Reason.NotArmed -> when (cause) {
            NotArmedCause.NO_SESSION -> ReasonCode.NOT_ARMED_NO_SESSION
            NotArmedCause.DRIVING_NOT_OBSERVED -> ReasonCode.NOT_ARMED_DRIVING_NOT_OBSERVED
            NotArmedCause.PARK_NOT_OBSERVED -> ReasonCode.NOT_ARMED_PARK_NOT_OBSERVED
            NotArmedCause.OTHER_SIDE_NOT_OBSERVED -> ReasonCode.NOT_ARMED_OTHER_SIDE_NOT_OBSERVED
            NotArmedCause.ALREADY_FIRED -> ReasonCode.ALREADY_FIRED
        }

        Reason.Armed -> ReasonCode.ARMED
        is Reason.DwellPending -> ReasonCode.DWELL_PENDING
        is Reason.SignalUnknown -> ReasonCode.SIGNAL_UNKNOWN
        is Reason.PolicyRestricted -> ReasonCode.POLICY_RESTRICTED
        is Reason.ConditionFalse -> ReasonCode.CONDITION_FALSE
        is Reason.ConditionUnknown -> ReasonCode.CONDITION_UNKNOWN
        is Reason.CooldownActive -> ReasonCode.COOLDOWN_ACTIVE
        is Reason.AlreadyRanThisTrip -> ReasonCode.ALREADY_RAN_THIS_TRIP
    }

/**
 * For the reasons that are about the driving policy ([ReasonCode.SIGNAL_UNKNOWN], [ReasonCode.POLICY_RESTRICTED]),
 * the policy's [DecisionCode]; null for every other reason.
 */
val Reason.decisionCode: DecisionCode?
    get() = when (this) {
        is Reason.PolicyRestricted -> decision.code
        is Reason.SignalUnknown -> DrivingDecision.Unknown(cause).code
        else -> null
    }

/**
 * The stable code of a rule's last-run [Outcome]: `never_fired`, `in_progress`, `ran`, `ran_reduced`, `failed`,
 * `held_back`. Never renamed or reused; new ones may be added.
 */
val Outcome.wire: String get() = name.lowercase()

/** A short plain sentence for the outcome. For the detail of a reduced run, see [RuleExplanation.lines]. */
val Outcome.sentence: String
    get() = when (this) {
        Outcome.NEVER_FIRED -> "Hasn't run yet."
        Outcome.IN_PROGRESS -> "Running now."
        Outcome.RAN -> "Ran."
        Outcome.RAN_REDUCED -> "Ran, but not completely."
        Outcome.FAILED -> "Didn't finish."
        Outcome.HELD_BACK -> "Skipped."
    }

/** The codes of this explanation's reasons, in order. */
val RuleExplanation.reasonCodes: List<ReasonCode> get() = reasons.map { it.code }
