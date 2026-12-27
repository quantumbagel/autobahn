// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprResult
import dev.quantumbagel.autobahn.vehicle.expr.ExprType
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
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
    const val MAX_COOLDOWN_MS = 86_400_000L

    private val ID = Regex("[a-z0-9][a-z0-9_-]{0,39}")
    private val COMMAND = Regex("[a-z][a-z0-9_.]{0,39}")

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
        val names = ExprNames.of(registry)
        rule.conditions.forEachIndexed { i, condition ->
            when (condition) {
                is Condition.Expr -> when (val compiled = Expression.compile(condition.text, names)) {
                    is ExprResult.Failed -> compiled.problems.forEach {
                        problems += RuleProblem(
                            "conditions[$i]",
                            "Condition ${i + 1} can't be read. ${it.message.replaceFirstChar { c -> c.uppercase() }}."
                        )
                    }

                    is ExprResult.Ok ->
                        if (compiled.value.type != ExprType.Flag) {
                            problems += RuleProblem(
                                "conditions[$i]",
                                "Make condition ${i + 1} a yes-or-no test. ${condition.text} gives ${compiled.value.type.words}."
                            )
                        }
                }
            }
        }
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
        if (rule.limits.cooldownMs !in 0..MAX_COOLDOWN_MS) problems += RuleProblem(
            "limits.cooldownMs",
            "Set a wait between runs of up to ${MAX_COOLDOWN_MS / 3_600_000} h."
        )
        return problems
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

            is Trigger.SignalCrossed -> {
                val descriptor = runCatching { SignalId(trigger.signal) }.getOrNull()?.let { registry[it] }
                when {
                    descriptor == null -> problems += RuleProblem(
                        "trigger.signal",
                        "There's no reading called ${trigger.signal}."
                    )

                    descriptor.kind != ValueKind.NUMBER -> problems += RuleProblem(
                        "trigger.signal",
                        "${descriptor.label} isn't a number, so it can't cross a level."
                    )
                }
                if (!trigger.threshold.isFinite()) problems += RuleProblem(
                    "trigger.threshold",
                    "Set the level to a number."
                )
            }

            is Trigger.SignalSwitched -> {
                val descriptor = runCatching { SignalId(trigger.signal) }.getOrNull()?.let { registry[it] }
                if (descriptor == null) {
                    problems += RuleProblem("trigger.signal", "There's no reading called ${trigger.signal}.")
                } else if (descriptor.kind != ValueKind.FLAG) {
                    problems += RuleProblem("trigger.signal", "${descriptor.label} doesn't turn on or off.")
                }
            }

            is Trigger.TimeOfDay -> {
                if (trigger.minuteOfDay !in 0 until 24 * 60) problems += RuleProblem("trigger.minuteOfDay", "Set a time of day.")
                if (trigger.days.any { it !in 1..7 }) problems += RuleProblem("trigger.days", "Choose days of the week.")
            }

            Trigger.CarConnected, Trigger.CarDisconnected, is Trigger.LightChanged -> Unit
        }
    }
}
