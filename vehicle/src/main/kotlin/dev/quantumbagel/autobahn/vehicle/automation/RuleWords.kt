// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.expr.BinaryOp
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprNode
import dev.quantumbagel.autobahn.vehicle.expr.ExprResult
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * What a rule reads and asks, in the words a person uses. The names expressions use (`fuel_level`) never reach a
 * person except where they write a formula themselves.
 */
class RuleWords(private val registry: SignalRegistry) {
    private val names = ExprNames.of(registry)

    /** A reading by its expression name or id, as it stands in a sentence: "fuel level". */
    fun signal(name: String): String = when (name) {
        PARKED -> "parked"
        else -> registry.byExprName(name)?.label?.replaceFirstChar { it.lowercase() } ?: name.replace('_', ' ')
    }

    /** An on/off reading as a statement: "the parking brake is on", "it's dark". */
    fun switched(name: String, on: Boolean): String = when (name) {
        PARKED -> if (on) "you're parked" else "you aren't parked"
        Signals.NIGHT.value -> if (on) "it's dark" else "it's light"
        Signals.FUEL_LOW.value -> if (on) "fuel is low" else "fuel isn't low"
        Signals.DRIVING_RESTRICTED.value -> if (on) "the car says it's moving" else "the car says it's standing"
        else -> "the ${signal(name)} is ${if (on) "on" else "off"}"
    }

    /** The change of an on/off reading, after "when": "the parking brake turns on", "fuel gets low". */
    fun switchedTo(name: String, on: Boolean, past: Boolean = false): String {
        val turns = if (past) "turned" else "turns"
        val gets = if (past) "got" else "gets"
        return when (name) {
            Signals.NIGHT.value -> "the car's display $turns to ${if (on) "night" else "day"}"
            Signals.FUEL_LOW.value -> if (on) "fuel $gets low" else "fuel ${if (past) "was" else "is"} no longer low"
            Signals.DRIVING_RESTRICTED.value -> "the car ${if (past) "said" else "says"} it's ${if (on) "moving" else "standing"}"
            else -> "the ${signal(name)} $turns ${if (on) "on" else "off"}"
        }
    }

    /**
     * A condition as it follows "Only if": "the fuel level is below 20 %", "you're parked and it's dark". A formula
     * that no sentence covers stays a formula, with the readings' own names in it.
     */
    fun condition(text: String): String {
        val expression = (Expression.compile(text, names) as? ExprResult.Ok)?.value ?: return plain(text)
        return sentence(expression.tree) ?: plain(text)
    }

    /** [text], one of the engine's sentences or a formula, with readings by name instead of by id. */
    fun plain(text: String): String = RAW.replace(text) { m ->
        val name = m.value
        if (name == PARKED || registry.byExprName(name) != null) signal(name) else name
    }

    private fun sentence(node: ExprNode): String? = when (node) {
        is ExprNode.Name -> if (names.isFlag(node.name)) switched(node.name, true) else null
        is ExprNode.Not -> (node.operand as? ExprNode.Name)?.takeIf { names.isFlag(it.name) }?.let { switched(it.name, false) }
        is ExprNode.Binary -> when {
            node.op == BinaryOp.AND -> joined(node, BinaryOp.AND, " and ")
            node.op == BinaryOp.OR -> joined(node, BinaryOp.OR, " or ")
            node.op.isComparison -> comparison(node)
            else -> null
        }

        else -> null
    }

    /** Both sides, unless one mixes "and" with "or": then only the formula says which belongs to which. */
    private fun joined(node: ExprNode.Binary, op: BinaryOp, word: String): String? {
        val sides = listOf(node.left, node.right)
        if (sides.any { it is ExprNode.Binary && it.op != op && !it.op.isComparison }) return null
        return sides.map { sentence(it) ?: return null }.joinToString(word)
    }

    private fun comparison(node: ExprNode.Binary): String? {
        val (name, value, op) = when {
            node.left is ExprNode.Name -> Triple(node.left as ExprNode.Name, node.right, node.op)
            node.right is ExprNode.Name -> Triple(node.right as ExprNode.Name, node.left, node.op.mirrored())
            else -> return null
        }
        if (value is ExprNode.Bool && names.isFlag(name.name)) {
            return when (op) {
                BinaryOp.EQ -> switched(name.name, value.value)
                BinaryOp.NE -> switched(name.name, !value.value)
                else -> null
            }
        }
        val amount = when (value) {
            is ExprNode.GearLiteral -> value.position.wire.replaceFirstChar { it.uppercase() }
            else -> literal(value)?.let { (n, unit) -> amount(n, unit?.symbol) } ?: return null
        }
        val what = "the ${signal(name.name)}"
        return when (op) {
            BinaryOp.LT -> "$what is below $amount"
            BinaryOp.LE -> "$what is $amount or less"
            BinaryOp.GT -> "$what is above $amount"
            BinaryOp.GE -> "$what is $amount or more"
            BinaryOp.EQ -> "$what is $amount"
            BinaryOp.NE -> "$what isn't $amount"
            else -> null
        }
    }

    companion object {
        /** The expression language's name for "in verified Park". */
        val PARKED: String = ExprNames.IS_PARKED.name

        /** Names with an underscore: the others ("speed", "gear") are words already. */
        private val RAW = Regex("""\b[a-z][a-z0-9]*(?:_[a-z0-9]+)+\b""")

        /** "20 %", "4.5 °C", "3". */
        fun amount(value: Double, unit: String?): String = number(value) + unit?.let { " $it" }.orEmpty()

        /** A minute of the day on the 24-hour clock: "08:05". [dev.quantumbagel.autobahn.vehicle.signals.Units] says it the person's way. */
        fun time(minuteOfDay: Int): String = "%02d:%02d".format(Locale.ROOT, minuteOfDay / 60, minuteOfDay % 60)

        /** "every day", "on weekdays", "on weekends", "on Monday and Friday". */
        fun days(days: List<Int>): String {
            val chosen = days.toSortedSet()
            return when {
                chosen.isEmpty() || chosen.size == 7 -> "every day"
                chosen == sortedSetOf(1, 2, 3, 4, 5) -> "on weekdays"
                chosen == sortedSetOf(6, 7) -> "on weekends"
                else -> {
                    val names = chosen.map { DayOfWeek.of(it).getDisplayName(TextStyle.FULL, Locale.ENGLISH) }
                    "on " + if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
                }
            }
        }

        /** Without the ".0" of a whole number. */
        fun number(value: Double): String = if (value == Math.rint(value)) value.toLong().toString() else value.toString()

        /** A number as written, a minus sign included, with its unit. */
        internal fun literal(node: ExprNode): Pair<Double, ExprUnit?>? = when (node) {
            is ExprNode.Literal -> node.amount to node.unit
            is ExprNode.Negate -> (node.operand as? ExprNode.Literal)?.let { -it.amount to it.unit }
            else -> null
        }

        internal fun BinaryOp.mirrored(): BinaryOp = when (this) {
            BinaryOp.LT -> BinaryOp.GT
            BinaryOp.LE -> BinaryOp.GE
            BinaryOp.GT -> BinaryOp.LT
            BinaryOp.GE -> BinaryOp.LE
            else -> this
        }

        internal fun ExprNames.isFlag(name: String): Boolean =
            typeOf(name) == dev.quantumbagel.autobahn.vehicle.expr.ExprType.Flag
    }
}
