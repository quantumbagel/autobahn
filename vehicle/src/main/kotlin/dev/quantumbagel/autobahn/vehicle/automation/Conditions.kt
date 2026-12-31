// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

/** What the car can be doing for a rule. Both need evidence: a state nobody knows is neither. */
@Serializable
enum class CarState { PARKED, DRIVING }

/**
 * What must be so as well when a rule's trigger fires. Several are "and". One that can't be shown to be so doesn't hold:
 * a reading that is missing, too old or not from a trusted source never lets a rule run.
 */
@Serializable
sealed interface Condition {
    /**
     * Only while the car is in verified Park, or while it is driving, as the driving policy decides. The engine asks this
     * again right before each action, because the car can have moved since the trigger.
     */
    @Serializable
    @SerialName("while")
    data class While(val state: CarState) : Condition

    /**
     * Only from [fromMinute] (0 to 1439) up to [untilMinute] (1 to 1440), local time, on [days] (1 Monday to 7 Sunday;
     * empty: every day). A span that passes midnight belongs to the day it begins on.
     */
    @Serializable
    @SerialName("between")
    data class Between(val fromMinute: Int = 0, val untilMinute: Int = MIDNIGHT, val days: List<Int> = emptyList()) : Condition {
        val passesMidnight: Boolean get() = untilMinute <= fromMinute

        val allDay: Boolean get() = fromMinute == 0 && untilMinute == MIDNIGHT

        operator fun contains(now: LocalDateTime): Boolean {
            val minute = now.hour * 60 + now.minute
            val startedYesterday = passesMidnight && minute < untilMinute
            val inside = if (passesMidnight) minute >= fromMinute || startedYesterday else minute in fromMinute until untilMinute
            val began = if (startedYesterday) now.minusDays(1) else now
            return inside && (days.isEmpty() || began.dayOfWeek.value in days)
        }

        companion object {
            /** The end of the day, as a minute of it. */
            const val MIDNIGHT: Int = 24 * 60
        }
    }

    /** Only while a number the car reports is above or below [level], in the signal's own unit. */
    @Serializable
    @SerialName("level")
    data class Level(val signal: String, val direction: Trigger.Direction, val level: Double) : Condition
}

/** What a [Condition] comes to at one moment, and [why] as far as there is more to say. Only [Holds] lets a rule run. */
internal sealed interface Verdict {
    val why: String

    data object Holds : Verdict {
        override val why: String get() = ""
    }

    data class Fails(override val why: String = "") : Verdict

    /** Nobody can say whether it is so. */
    data class Unsure(override val why: String) : Verdict
}

/** Compares conditions with the car as [VehicleView] has it and with the local time, null where there is none. */
internal class ConditionCheck(private val registry: SignalRegistry) {
    private val words = RuleWords(registry)

    fun check(condition: Condition, view: VehicleView, now: LocalDateTime?): Verdict = when (condition) {
        is Condition.While -> notAs(condition.state, view.decision)
            ?.let { if (view.decision is DrivingDecision.Unknown) Verdict.Unsure(it) else Verdict.Fails(it) } ?: Verdict.Holds

        is Condition.Between -> when {
            now == null -> Verdict.Unsure("the time isn't known")
            now in condition -> Verdict.Holds
            else -> Verdict.Fails()
        }

        is Condition.Level -> level(condition, view)
    }

    private fun level(condition: Condition.Level, view: VehicleView): Verdict {
        val descriptor = registry[condition.signal] ?: return Verdict.Unsure("there's no reading called ${condition.signal}")
        // Of several sources a usable and trusted one comes first, so an untrusted one here means there is no better.
        val reading = view.signals.reading(descriptor.id)
        val seen = reading.describe(words.signal(condition.signal))
        val amount = reading.number ?: return Verdict.Unsure(seen)
        if (!reading.isTrusted) return Verdict.Unsure("${words.signal(condition.signal)} doesn't come from the car")
        val holds = when (condition.direction) {
            Trigger.Direction.ABOVE -> amount > condition.level
            Trigger.Direction.BELOW -> amount < condition.level
        }
        return if (holds) Verdict.Holds else Verdict.Fails(seen)
    }

    companion object {
        /** Null if [decision] shows that the car is [state]; otherwise why not, as a sentence. */
        fun notAs(state: CarState, decision: DrivingDecision): String? = when (state) {
            CarState.PARKED -> when (decision) {
                is DrivingDecision.VerifiedPark -> null
                is DrivingDecision.Unknown -> "Park couldn't be confirmed."
                is DrivingDecision.Driving, DrivingDecision.OffTrip -> "The car wasn't in Park."
            }

            CarState.DRIVING -> when (decision) {
                is DrivingDecision.Driving -> null
                is DrivingDecision.Unknown -> "Driving couldn't be confirmed."
                is DrivingDecision.VerifiedPark, DrivingDecision.OffTrip -> "The car wasn't driving."
            }
        }
    }
}
