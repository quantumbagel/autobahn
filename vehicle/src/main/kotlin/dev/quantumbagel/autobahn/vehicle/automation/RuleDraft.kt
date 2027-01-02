// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

/**
 * A rule while a person writes it: any part may still be missing. It becomes an [AutomationRule] with [rule], which is
 * what is validated, shown and approved; a draft itself never runs and is never stored.
 */
data class RuleDraft(
    val name: String = "",
    val trigger: Trigger? = null,
    val conditions: List<Condition> = emptyList(),
    val actions: List<ActionSpec> = emptyList(),
    val once: Boolean = false,
    /** The rule this changes, or null for a new one. */
    val ruleId: String? = null,
) {
    /** What a draft still lacks before it is a rule at all. */
    enum class Missing { TRIGGER, ACTION, LEVEL }

    /** A level the person emptied or mistyped is not a number (`NaN`): never the last one that was. */
    val missing: Missing?
        get() = when {
            trigger == null -> Missing.TRIGGER
            trigger is Trigger.SignalCrossed && !trigger.threshold.isFinite() -> Missing.LEVEL
            conditions.any { it is Condition.Level && !it.level.isFinite() } -> Missing.LEVEL
            actions.isEmpty() -> Missing.ACTION
            else -> null
        }

    /** Days live on a time trigger, or on its time condition. Keep them when switching either way. */
    fun triggered(next: Trigger): RuleDraft {
        val time = trigger as? Trigger.TimeOfDay
        val span = conditions.filterIsInstance<Condition.Between>().singleOrNull()
        return when {
            next is Trigger.TimeOfDay && time == null -> copy(
                trigger = next.copy(days = span?.days ?: next.days),
                conditions = conditions.filterNot { it is Condition.Between },
            )
            next !is Trigger.TimeOfDay && time != null && time.days.isNotEmpty() ->
                copy(trigger = next, conditions = conditions + Condition.Between(days = time.days))
            else -> copy(trigger = next)
        }
    }

    /** The rule as it stands, or null while something is [missing]. [name] is used when none was typed. */
    fun rule(id: String, name: String = this.name): AutomationRule? {
        val trigger = trigger ?: return null
        if (missing != null) return null
        return AutomationRule(
            id = id,
            name = this.name.trim().ifEmpty { name.trim() }.take(RuleValidator.MAX_NAME).trim(),
            trigger = trigger,
            conditions = conditions,
            actions = actions,
            once = once,
        )
    }

    companion object {
        fun of(rule: AutomationRule): RuleDraft =
            RuleDraft(rule.name, rule.trigger, rule.conditions, rule.actions, rule.once, ruleId = rule.id)

        /** An id for a rule called [name], made of its letters and digits, that is not one of [taken]. */
        fun newId(name: String, taken: Set<String>): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trim('-').ifEmpty { "rule" }
            return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        }
    }
}
