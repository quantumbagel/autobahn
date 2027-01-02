// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

enum class ApprovalState { UNAPPROVED, APPROVED, PAUSED }

/**
 * What a person reviews before approving: the trigger, the conditions and the actions as plain sentences ("When you
 * park", "Only if the fuel level is below 20 %", "Open Spotify"), and whether it is for one time, plus the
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
    /** It is for one time ([ONCE]). */
    val once: Boolean,
    val notes: List<String>,
    /** Why it can't be approved here, a sentence each: what is wrong with the rule, or an action this device lacks. */
    val problems: List<String> = emptyList(),
) {
    /** What an edit would remove or relax. The old wording goes beside the proposed preview for review. */
    fun removedBy(old: AutomationRule, next: AutomationRule): List<String> = buildList {
        val span = next.conditions.filterIsInstance<Condition.Between>().singleOrNull()
        val days = (next.trigger as? Trigger.TimeOfDay)?.days ?: span?.days.orEmpty()
        fun addsDays(before: List<Int>) = before.isNotEmpty() && (days.isEmpty() || days.any { it !in before })
        if (old.trigger is Trigger.TimeOfDay && addsDays(old.trigger.days)) add(trigger)
        old.conditions.forEachIndexed { index, condition ->
            val lost = when (condition) {
                is Condition.Between -> addsDays(condition.days) || !condition.allDay && (
                    span == null || span.fromMinute < condition.fromMinute || span.untilMinute > condition.untilMinute ||
                            span.passesMidnight != condition.passesMidnight
                )
                is Condition.While -> condition !in next.conditions
                is Condition.Level -> next.conditions.filterIsInstance<Condition.Level>().none {
                    it.signal == condition.signal && it.direction == condition.direction &&
                            if (it.direction == Trigger.Direction.ABOVE) it.level >= condition.level else it.level <= condition.level
                }
            }
            if (lost) add(conditions[index])
        }
        val remaining = next.actions.toMutableList()
        old.actions.forEachIndexed { index, action -> if (!remaining.remove(action)) add(actions[index]) }
        if (old.once && !next.once) add(ONCE)
    }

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
        if (once) appendLine(ONCE)
        notes.forEach { appendLine(it) }
        if (state == ApprovalState.UNAPPROVED) appendLine("Nothing happens until you approve it.")
    }.trimEnd()

    companion object {
        const val ONCE: String = "It tries once, then pauses, even if an action fails."
    }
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
        }
        val words = RuleWords(registry)
        val problems = RuleValidator.validate(rule, registry).mapTo(ArrayList()) { it.message }
        val checks = RuleReadings.of(rule).map(reading) + rule.actions.map { executor?.check(it) ?: ActionCheck.Fine }
        checks.forEach { check ->
            when (check) {
                ActionCheck.Fine -> Unit
                is ActionCheck.Note -> notes += check.what
                is ActionCheck.Refused -> problems += check.why
            }
        }
        rule.conditions.forEach { c ->
            when (c) {
                Condition.While(CarState.PARKED) -> notes += "It won't run while Park can't be confirmed."
                is Condition.Level -> notes += "If a reading is missing or too old, it doesn't run."
                else -> Unit
            }
        }
        val actions = rule.actions.map { a ->
            val described = executor?.describe(a) ?: ActionDescriber.describe(a)
            // A raw command id ("open_app (app=…)") stays as it is; words get a capital, as a sentence.
            if (described.startsWith(a.command)) described else described.replaceFirstChar { it.uppercase() }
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
            conditions = rule.conditions.map { c -> words.condition(c).replaceFirstChar { it.uppercase() } },
            actions = actions,
            once = rule.once,
            notes = notes.distinct(),
            problems = problems.distinct(),
        )
    }

    /** The trigger as a person would say it: "When you park", "When the speed rises above 50 km/h". */
    fun describeTrigger(trigger: Trigger, registry: SignalRegistry): String = when (trigger) {
        is Trigger.BecameParked -> "When you park"
        is Trigger.StartedDriving -> "When you start driving"
        is Trigger.SignalCrossed -> {
            val words = RuleWords(registry)
            val word = if (trigger.direction == Trigger.Direction.ABOVE) "rises above" else "falls below"
            "When the ${words.signal(trigger.signal)} $word ${words.level(trigger.signal, trigger.threshold)}"
        }

        is Trigger.SignalSwitched -> "When ${RuleWords(registry).switchedTo(trigger.signal, trigger.on)}"
        Trigger.CarConnected -> "When your car connects"
        Trigger.CarDisconnected -> "When your car disconnects"
        is Trigger.TimeOfDay -> "At ${RuleWords.time(trigger.minuteOfDay)} ${RuleWords.days(trigger.days)}"
    }

    const val AWAY = "Autobahn must be running or your car connected. Missed times aren’t replayed when the app restarts."

    private fun seconds(ms: Long): String = RuleWords.number(ms / 1000.0) + " s"
}

/** The car readings a rule uses, in its trigger and its conditions. */
object RuleReadings {
    fun of(rule: AutomationRule): List<SignalId> {
        val trigger = when (val t = rule.trigger) {
            is Trigger.SignalCrossed -> t.signal
            is Trigger.SignalSwitched -> t.signal
            else -> null
        }
        return (listOfNotNull(trigger) + rule.conditions.filterIsInstance<Condition.Level>().map { it.signal }).mapNotNull(::idOf).distinct()
    }

    /** Null for what can't be the id of a reading at all. */
    fun idOf(signal: String): SignalId? = runCatching { SignalId(signal) }.getOrNull()
}

internal object ActionDescriber {
    fun describe(action: ActionSpec): String =
        if (action.parameters.isEmpty()) action.command
        else action.command + " (" + action.parameters.toSortedMap().entries.joinToString(", ") { "${it.key}=${it.value}" } + ")"
}
