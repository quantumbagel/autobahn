// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.automation.RuleWords.Companion.isFlag
import dev.quantumbagel.autobahn.vehicle.automation.RuleWords.Companion.mirrored
import dev.quantumbagel.autobahn.vehicle.expr.BinaryOp
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprNode
import dev.quantumbagel.autobahn.vehicle.expr.ExprResult
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

/** One "only if" of a [RuleDraft]. All of a rule's conditions must hold. */
sealed interface DraftCondition {
    /** The expression it stands for. */
    val text: String

    /** A reading above or below a level, in [unit] as the person gave it. */
    data class Level(
        val signal: String,
        val above: Boolean,
        val amount: Double,
        val unit: ExprUnit?,
        /** The text it was read from, kept so that opening a rule and saving it changes nothing. */
        private val read: String? = null,
    ) : DraftCondition {
        override val text: String
            get() = read ?: "$signal ${if (above) ">" else "<"} ${RuleWords.amount(amount, unit?.symbol)}"
    }

    /** An on/off reading, or [RuleWords.PARKED]. */
    data class Switched(val signal: String, val on: Boolean, private val read: String? = null) : DraftCondition {
        override val text: String get() = read ?: if (on) signal else "not $signal"
    }

    /** Anything else, as written. */
    data class Formula(override val text: String) : DraftCondition

    companion object {
        /** [text] as the simplest of the three that means exactly the same. */
        fun read(text: String, names: ExprNames): DraftCondition {
            val tree = (Expression.compile(text, names) as? ExprResult.Ok)?.value?.tree ?: return Formula(text)
            return when {
                tree is ExprNode.Name && names.isFlag(tree.name) -> Switched(tree.name, true, text)
                tree is ExprNode.Not -> (tree.operand as? ExprNode.Name)?.takeIf { names.isFlag(it.name) }
                    ?.let { Switched(it.name, false, text) } ?: Formula(text)

                tree is ExprNode.Binary -> level(tree, text) ?: Formula(text)
                else -> Formula(text)
            }
        }

        private fun level(node: ExprNode.Binary, text: String): Level? {
            val named = node.left as? ExprNode.Name
            val name = named ?: node.right as? ExprNode.Name ?: return null
            val op = if (named != null) node.op else node.op.mirrored()
            if (op != BinaryOp.GT && op != BinaryOp.LT) return null
            val (amount, unit) = RuleWords.literal(if (named != null) node.right else node.left) ?: return null
            return Level(name.name, op == BinaryOp.GT, amount, unit, text)
        }
    }
}

/**
 * A rule while a person writes it: any part may still be missing. It becomes an [AutomationRule] with [rule], which is
 * what is validated, shown and approved; a draft itself never runs and is never stored.
 */
data class RuleDraft(
    val name: String = "",
    val trigger: Trigger? = null,
    val conditions: List<DraftCondition> = emptyList(),
    val actions: List<ActionSpec> = emptyList(),
    val limits: Limits = Limits(),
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
            conditions.any { it is DraftCondition.Level && !it.amount.isFinite() } -> Missing.LEVEL
            actions.isEmpty() -> Missing.ACTION
            else -> null
        }

    /** The rule as it stands, or null while something is [missing]. [name] is used when none was typed. */
    fun rule(id: String, name: String = this.name): AutomationRule? {
        val trigger = trigger ?: return null
        if (missing != null) return null
        return AutomationRule(
            id = id,
            name = this.name.trim().ifEmpty { name.trim() }.take(RuleValidator.MAX_NAME).trim(),
            trigger = trigger,
            conditions = conditions.map { Condition.Expr(it.text) },
            actions = actions,
            limits = limits,
        )
    }

    companion object {
        fun of(rule: AutomationRule, registry: SignalRegistry): RuleDraft {
            val names = ExprNames.of(registry)
            return RuleDraft(
                name = rule.name,
                trigger = rule.trigger,
                conditions = rule.conditions.map {
                    when (it) {
                        is Condition.Expr -> DraftCondition.read(it.text, names)
                    }
                },
                actions = rule.actions,
                limits = rule.limits,
                ruleId = rule.id,
            )
        }

        /** An id for a rule called [name], made of its letters and digits, that is not one of [taken]. */
        fun newId(name: String, taken: Set<String>): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trim('-').ifEmpty { "rule" }
            return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
        }
    }
}
