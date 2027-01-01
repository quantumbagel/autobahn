// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind

/** One thing wrong with a rule: which [field], and what. */
data class RuleProblem(val field: String, val message: String)

/** Checks a rule against the signal registry before it is stored or shown for approval. */
object RuleValidator {
    const val MAX_NAME = 60
    const val MAX_CONDITIONS = 4
    const val MAX_ACTIONS = 5
    const val MAX_PARAMETER_CHARS = 200
    const val MAX_DWELL_MS = 30_000L

    private val ID = Regex("[a-z0-9][a-z0-9_-]{0,39}")
    private val COMMAND = Regex("[a-z][a-z0-9_.]{0,39}")

    internal fun isTime(minuteOfDay: Int): Boolean = minuteOfDay in 0 until Condition.Between.MIDNIGHT

    internal fun areDays(days: List<Int>): Boolean = days.all { it in 1..7 }

    fun validate(rule: AutomationRule, registry: SignalRegistry): List<RuleProblem> {
        val problems = ArrayList<RuleProblem>()
        if (!ID.matches(rule.id)) problems += RuleProblem(
            "id",
            "Use an id of 1 to 40 lower-case letters, digits, - or _."
        )
        if (rule.name.isBlank() || rule.name.length > MAX_NAME) problems += RuleProblem(
            "name",
            "Give it a name of 1 to $MAX_NAME characters."
        )
        if (rule.revision < 1) problems += RuleProblem("revision", "Start the revision at 1.")
        checkTrigger(rule.trigger, registry, problems)
        if (rule.conditions.size > MAX_CONDITIONS) problems += RuleProblem(
            "conditions",
            "Use at most $MAX_CONDITIONS conditions."
        )
        rule.conditions.forEachIndexed { i, condition -> checkCondition(condition, rule.trigger, "conditions[$i]", registry, problems) }
        if (rule.conditions.count { it is Condition.While } > 1) {
            problems += RuleProblem("conditions", "Choose either parked or driving.")
        }
        if (rule.conditions.count { it is Condition.Between } > 1) problems += RuleProblem("conditions", "Use one span of time.")
        if (rule.actions.isEmpty() || rule.actions.size > MAX_ACTIONS) problems += RuleProblem(
            "actions",
            "Give it 1 to $MAX_ACTIONS actions."
        )
        rule.actions.forEachIndexed { i, action ->
            if (!COMMAND.matches(action.command)) problems += RuleProblem(
                "actions[$i]",
                "Use a command id of lower-case letters, digits, _ or ., starting with a letter."
            )
            action.parameters.forEach { (k, v) ->
                if (k.isBlank() || k.length > MAX_PARAMETER_CHARS || v.length > MAX_PARAMETER_CHARS) {
                    problems += RuleProblem(
                        "actions[$i].parameters",
                        "Fill in ${k.take(20).ifBlank { "each setting" }} in $MAX_PARAMETER_CHARS characters or fewer."
                    )
                }
            }
        }
        return problems
    }

    /** Also what could never come true with this [trigger], or what it says already. */
    private fun checkCondition(
        condition: Condition, trigger: Trigger, field: String, registry: SignalRegistry, problems: MutableList<RuleProblem>,
    ) {
        when (condition) {
            is Condition.While -> if (
                trigger is Trigger.BecameParked && condition.state == CarState.DRIVING ||
                trigger is Trigger.StartedDriving && condition.state == CarState.PARKED
            ) problems += RuleProblem(field, "It would never run: you can't park and drive at once.")

            is Condition.Between -> when {
                trigger is Trigger.TimeOfDay ->
                    problems += RuleProblem(field, "It runs at a time of day already. Choose the time and the days there.")

                !isTime(condition.fromMinute) || condition.untilMinute !in 1..Condition.Between.MIDNIGHT ||
                        condition.fromMinute == condition.untilMinute -> problems += RuleProblem(field, "Set two different times of day.")

                !areDays(condition.days) -> problems += RuleProblem(field, "Choose days of the week.")
                condition.allDay && condition.days.isEmpty() -> problems += RuleProblem(field, "Set a time or choose days.")
            }

            is Condition.Level -> checkLevel(condition.signal, condition.level, field, registry, problems)
        }
    }

    private fun checkLevel(signal: String, level: Double, field: String, registry: SignalRegistry, problems: MutableList<RuleProblem>) {
        val descriptor = registry[signal]
        when {
            descriptor == null -> problems += RuleProblem(field, "There's no reading called $signal.")
            descriptor.kind != ValueKind.NUMBER -> problems += RuleProblem(field, "${descriptor.label} isn't a number, so it has no level.")
        }
        if (!level.isFinite()) problems += RuleProblem(field, "Set the level to a number.")
    }

    private fun checkTrigger(trigger: Trigger, registry: SignalRegistry, problems: MutableList<RuleProblem>) {
        when (trigger) {
            is Trigger.BecameParked -> if (trigger.dwellMs !in 0..MAX_DWELL_MS) problems += RuleProblem(
                "trigger.dwellMs",
                "Set a wait in Park of up to ${MAX_DWELL_MS / 1000} s."
            )

            is Trigger.StartedDriving -> if (trigger.parkedDwellMs !in 0..MAX_DWELL_MS) problems += RuleProblem(
                "trigger.parkedDwellMs",
                "Set a wait in Park of up to ${MAX_DWELL_MS / 1000} s."
            )

            is Trigger.SignalCrossed -> checkLevel(trigger.signal, trigger.threshold, "trigger", registry, problems)

            is Trigger.SignalSwitched -> {
                val descriptor = registry[trigger.signal]
                if (descriptor == null) {
                    problems += RuleProblem("trigger.signal", "There's no reading called ${trigger.signal}.")
                } else if (descriptor.kind != ValueKind.FLAG) {
                    problems += RuleProblem("trigger.signal", "${descriptor.label} doesn't turn on or off.")
                }
            }

            is Trigger.TimeOfDay -> {
                if (!isTime(trigger.minuteOfDay)) problems += RuleProblem("trigger.minuteOfDay", "Set a time of day.")
                if (!areDays(trigger.days)) problems += RuleProblem("trigger.days", "Choose days of the week.")
            }

            Trigger.CarConnected, Trigger.CarDisconnected -> Unit
        }
    }
}
