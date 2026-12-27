// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause

/** What happened the last time the rule's trigger fired. */
enum class Outcome {
    /** The trigger has never fired. */
    NEVER_FIRED,

    /** A firing is claimed or executing. */
    IN_PROGRESS,

    /** The last firing ran its actions. */
    RAN,

    /**
     * The last firing carried out its actions but at least one in a reduced form ([ActionResult.Partial]); the last
     * run's detail says how. Cooldown and once-per-trip count it as having run.
     */
    RAN_REDUCED,

    /** The last firing started and an action failed or the run stopped part way. */
    FAILED,

    /** The last firing was held back; see [RuleExplanation.lastRun]'s hold reason. */
    HELD_BACK,
}

/**
 * One thing standing between "now" and the rule running, or one fact about it. Generated from data, never from model
 * text, so an assistant can read it out and a UI can show it. [text] is one short sentence ("Waiting. You haven't
 * driven yet."); branch on [code], not on it.
 */
sealed interface Reason {
    val text: String

    /** Never approved, or edited since it was approved. Nothing else matters until a person approves it. */
    data object Unapproved : Reason {
        override val text: String get() = "Not approved yet."
    }

    data object Paused : Reason {
        override val text: String get() = "Paused."
    }

    data object NoCarSession : Reason {
        override val text: String get() = "Waiting for a car to connect."
    }

    /** The trigger is not armed, so the next matching edge would not fire. */
    data class NotArmed(val cause: NotArmedCause) : Reason {
        override val text: String
            get() = when (cause) {
                NotArmedCause.NO_SESSION -> "Waiting for a car to connect."
                NotArmedCause.DRIVING_NOT_OBSERVED -> "Waiting. You haven't driven yet."
                NotArmedCause.PARK_NOT_OBSERVED -> "Waiting. You haven't parked yet."
                NotArmedCause.OTHER_SIDE_NOT_OBSERVED -> "Waiting for the reading to go the other way first."
                NotArmedCause.ALREADY_FIRED -> "Already ran. It can run again after the opposite happens."
            }
    }

    /** Armed and waiting for the trigger's edge. */
    data object Armed : Reason {
        override val text: String get() = "Ready."
    }

    /** The edge's evidence has started but has not yet persisted for the dwell. */
    data class DwellPending(val remainingMs: Long) : Reason {
        override val text: String get() = "Almost. Confirming for ${durationText(remainingMs)} more."
    }

    /** No proof of Park or of driving: a sensor gap, a stop without a gear, a dropped link. */
    data class SignalUnknown(val cause: UnknownCause, val detail: String) : Reason {
        override val text: String get() = detail
    }

    /** The rule has actions that run only in verified Park, and the car is not in verified Park right now. */
    data class PolicyRestricted(val decision: DrivingDecision) : Reason {
        override val text: String
            get() = when (decision) {
                is DrivingDecision.Driving -> "Needs Park to run. You're driving."
                is DrivingDecision.Unknown -> "Needs Park to run. Can't confirm Park."
                else -> "Needs Park to run."
            }
    }

    /** [condition] is the expression; [words] is how a person reads it ("the fuel level is above 20 %"). */
    data class ConditionFalse(val condition: String, val detail: String, val words: String = condition) : Reason {
        override val text: String
            get() = "Waiting. It only runs if $words" + (if (detail.isEmpty()) "." else " ($detail).")
    }

    /** A condition's reading is unknown, so the condition is not satisfied. */
    data class ConditionUnknown(val condition: String, val why: String, val words: String = condition) : Reason {
        override val text: String get() = "Can't check if $words" + (if (why.isEmpty()) "." else " ($why).")
    }

    data class CooldownActive(val untilMs: Long) : Reason {
        override val text: String get() = "Ran recently. Waiting before it can run again."
    }

    data class AlreadyRanThisTrip(val runKey: RunKey) : Reason {
        override val text: String get() = "Already ran this trip."
    }
}

/** A short human duration for explanations: "less than a second", "7 s", "4 min", "1 h 5 min" (rounded up). */
internal fun durationText(ms: Long): String {
    if (ms < 1000) return "less than a second"
    val s = (ms + 999) / 1000
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${(s + 59) / 60} min"
        else -> "${s / 3600} h ${(s % 3600 + 59) / 60} min"
    }
}

/**
 * A structured answer to "why did this run, or why is it idle", for one rule at one moment.
 *
 * @param outcome what the last firing came to.
 * @param reasons what is true now, most basic first: why it would not run on the next edge, or that it is armed.
 *   Empty only when nothing at all stands in the way and the trigger is waiting for its edge.
 * @param lastRun the last firing's record: when, why, what ran or why not.
 */
data class RuleExplanation(
    val ruleId: String,
    val atMs: Long,
    val outcome: Outcome,
    val reasons: List<Reason>,
    val lastRun: RunRecord?,
) {
    /** The last run and the reasons as short sentences ("Ran when you parked.", "Waiting. You haven't driven yet."). */
    fun lines(): List<String> = buildList {
        lastRun?.let { add(lastRunSentence(it)) }
        reasons.forEach {
            add(
                if (it is Reason.CooldownActive && it.untilMs > atMs) {
                    "Ran recently. It can run again in ${durationText(it.untilMs - atMs)}."
                } else {
                    it.text
                },
            )
        }
    }

    private fun lastRunSentence(run: RunRecord): String = run.sentence

    inline fun <reified R : Reason> has(): Boolean = reasons.any { it is R }
}

/** What this firing came to, and why ("Ran when you parked.", "Skipped. It ran too recently."). */
val RunRecord.sentence: String
    get() {
        val because = why.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
        val after = if (detail.isBlank()) "" else " $detail"
        return when (status) {
            RunStatus.EXECUTED -> "Ran$because."
            RunStatus.EXECUTED_REDUCED -> "Ran$because, but not completely.$after"
            RunStatus.CLAIMED, RunStatus.EXECUTING -> "Running now."
            RunStatus.PARTIAL -> "Stopped part way.$after"
            RunStatus.FAILED -> "Didn't finish.$after"
            RunStatus.HELD_BACK -> when (holdReason) {
                HoldReason.ONCE_PER_TRIP -> "Skipped. It already ran this trip."
                HoldReason.COOLDOWN -> "Skipped. It ran too recently."
                HoldReason.INTERRUPTED -> "Stopped when the app restarted. This run won't repeat."
                HoldReason.RULE_CHANGED -> "Skipped. The rule changed before it ran."
                HoldReason.SESSION_ENDED -> "Skipped. The car disconnected first."
                HoldReason.POLICY_RESTRICTED -> "Skipped. The car wasn't in Park."
                HoldReason.CONDITION_FALSE, HoldReason.CONDITION_UNKNOWN, HoldReason.MISSED, null -> "Skipped.$after"
            }
        }
    }
