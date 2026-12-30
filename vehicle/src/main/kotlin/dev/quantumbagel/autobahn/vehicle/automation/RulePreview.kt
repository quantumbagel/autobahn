// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

enum class ApprovalState { UNAPPROVED, APPROVED, PAUSED }

/**
 * What a person reviews before approving: the trigger, the conditions and the actions as plain sentences ("When you
 * park", "Only if the fuel level is below 20 %", "Open Spotify, only in Park", "At most every 10 min. Once per trip."), plus the
 * [fingerprint] of exactly what was described. Approval is given for that fingerprint, so a rule edited after the
 * preview cannot be approved by mistake. Each line is complete on its own: show it as it is, without a "When:" label.
 */
data class RulePreview(
    val ruleId: String,
    val name: String,
    val fingerprint: String,
    val state: ApprovalState,
    val trigger: String,
    val conditions: List<String>,
    val actions: List<String>,
    val limits: String,
    val notes: List<String>,
    /** Some action runs only while Park is confirmed. New rules have no such condition; older ones may. */
    val parkOnly: Boolean = false,
    /** Why it can't be approved here, a sentence each: what is wrong with the rule, or an action this device lacks. */
    val problems: List<String> = emptyList(),
) {
    /** The whole preview as readable text, one line each. */
    fun text(): String = buildString {
        val status = when (state) {
            ApprovalState.UNAPPROVED -> "Not approved yet."
            ApprovalState.APPROVED -> "Approved."
            ApprovalState.PAUSED -> "Paused."
        }
        appendLine("$name. $status")
        appendLine(trigger)
        conditions.forEach { appendLine(it) }
        actions.forEach { appendLine(it) }
        appendLine(limits)
        notes.forEach { appendLine(it) }
    }.trimEnd()
}

object RulePreviewer {
    /** [reading] says whether a car reading the rule uses can arrive here; see [RuleReadings]. */
    fun preview(
        rule: AutomationRule,
        registry: SignalRegistry,
        executor: ActionExecutor? = null,
        reading: (SignalId) -> ActionCheck = { ActionCheck.Fine },
    ): RulePreview {
        val notes = ArrayList<String>()
        when (val t = rule.trigger) {
            is Trigger.BecameParked ->
                notes += "It counts once Park holds for ${seconds(t.dwellMs)} after driving. Connecting while parked doesn't count."

            is Trigger.StartedDriving ->
                notes += "It counts the first drive after connecting. To count again, park for ${seconds(t.parkedDwellMs)} first."
            is Trigger.SignalCrossed -> Unit
            is Trigger.SignalSwitched ->
                notes += "It counts only changes while your car is connected."

            Trigger.CarConnected, Trigger.CarDisconnected -> Unit
            is Trigger.TimeOfDay -> notes += AWAY
            is Trigger.LightChanged -> {
                notes += "Follows your car while it's connected, otherwise your phone's dark theme."
                notes += AWAY
            }
        }
        val words = RuleWords(registry)
        val problems = RuleValidator.validate(rule, registry).mapTo(ArrayList()) { it.message }
        val checks = RuleReadings.of(rule, registry).map(reading) + rule.actions.map { executor?.check(it) ?: ActionCheck.Fine }
        checks.forEach { check ->
            when (check) {
                ActionCheck.Fine -> Unit
                is ActionCheck.Note -> notes += check.what
                is ActionCheck.Refused -> problems += check.why
            }
        }
        val conditions = rule.conditions.map { c ->
            when (c) {
                is Condition.Expr -> "Only if ${words.condition(c.text)}"
            }
        }
        if (rule.conditions.isNotEmpty()) notes += "If a reading is missing or too old, it doesn't run."
        val actions = rule.actions.map { a ->
            val described = executor?.describe(a) ?: ActionDescriber.describe(a)
            // A raw command id ("open_app (app=…)") stays as it is; words get a capital, as a sentence.
            val line = if (described.startsWith(a.command)) described else described.replaceFirstChar { it.uppercase() }
            if (a.allowance == Allowance.VERIFIED_PARK_ONLY) "$line, only in Park" else line
        }
        if (rule.actions.any { it.allowance == Allowance.VERIFIED_PARK_ONLY }) {
            notes += "It won't run while you're driving or while Park can't be confirmed."
        }
        return RulePreview(
            ruleId = rule.id,
            name = rule.name,
            fingerprint = rule.fingerprint,
            state = when {
                !rule.isApproved -> ApprovalState.UNAPPROVED
                rule.paused -> ApprovalState.PAUSED
                else -> ApprovalState.APPROVED
            },
            trigger = describeTrigger(rule.trigger, registry),
            conditions = conditions,
            actions = actions,
            limits = describeLimits(rule.limits),
            notes = notes + if (rule.isApproved) emptyList() else listOf("Nothing happens until you approve it."),
            parkOnly = rule.actions.any { it.allowance == Allowance.VERIFIED_PARK_ONLY },
            problems = problems.distinct(),
        )
    }

    /** The trigger as a person would say it: "When you park", "When speed rises above 50 km/h". */
    fun describeTrigger(trigger: Trigger, registry: SignalRegistry): String = when (trigger) {
        is Trigger.BecameParked -> "When you park"
        is Trigger.StartedDriving -> "When you start driving"
        is Trigger.SignalCrossed -> {
            val d = runCatching { SignalId(trigger.signal) }.getOrNull()?.let { registry[it] }
            val label = RuleWords(registry).signal(trigger.signal)
            val unit = d?.unit?.let { " ${it.symbol}" } ?: ""
            val word = if (trigger.direction == Trigger.Direction.ABOVE) "rises above" else "falls below"
            "When $label $word ${trimmed(trigger.threshold)}$unit"
        }

        is Trigger.SignalSwitched -> "When ${RuleWords(registry).switchedTo(trigger.signal, trigger.on)}"
        Trigger.CarConnected -> "When your car connects"
        Trigger.CarDisconnected -> "When your car disconnects"
        is Trigger.TimeOfDay -> "At ${RuleWords.time(trigger.minuteOfDay)} ${RuleWords.days(trigger.days)}"
        is Trigger.LightChanged -> if (trigger.dark) "When it gets dark" else "When it gets light"
    }

    private const val AWAY = "Autobahn must be running or your car connected."

    /** The limits as a person would say them: "At most every 10 min. Once per trip.", "Only once. Then it pauses itself.", "No limit". */
    fun describeLimits(limits: Limits): String {
        if (limits.once) return "Only once. Then it pauses itself."
        val cooldown = if (limits.cooldownMs == 0L) null else "At most every ${durationOf(limits.cooldownMs)}."
        return when {
            cooldown != null && limits.oncePerTrip -> "$cooldown Once per trip."
            cooldown != null -> cooldown
            limits.oncePerTrip -> "Once per trip."
            else -> "No limit."
        }
    }

    private fun seconds(ms: Long): String = trimmed(ms / 1000.0) + " s"

    /** "30 s", "10 min", "1 h 30 min", "1.5 s": whole minutes and hours where they fit. */
    private fun durationOf(ms: Long): String {
        if (ms % 60_000L != 0L || ms < 60_000L) return seconds(ms)
        val min = ms / 60_000L
        return when {
            min < 60 -> "$min min"
            min % 60 == 0L -> "${min / 60} h"
            else -> "${min / 60} h ${min % 60} min"
        }
    }

    private fun trimmed(x: Double): String = RuleWords.number(x)
}

/** The car readings a rule uses, in its trigger and its conditions. */
object RuleReadings {
    fun of(rule: AutomationRule, registry: SignalRegistry): List<SignalId> {
        val names = ExprNames.of(registry)
        val trigger = when (val t = rule.trigger) {
            is Trigger.SignalCrossed -> t.signal
            is Trigger.SignalSwitched -> t.signal
            else -> null
        }
        val conditions = rule.conditions.flatMap { c ->
            when (c) {
                is Condition.Expr -> Expression.compile(c.text, names).valueOrNull?.readings.orEmpty()
            }
        }
        return (listOfNotNull(trigger?.let { runCatching { SignalId(it) }.getOrNull() }) +
                conditions.mapNotNull { registry.byExprName(it)?.id }).distinct()
    }
}

internal object ActionDescriber {
    fun describe(action: ActionSpec): String =
        if (action.parameters.isEmpty()) action.command
        else action.command + " (" + action.parameters.toSortedMap().entries.joinToString(", ") { "${it.key}=${it.value}" } + ")"
}
