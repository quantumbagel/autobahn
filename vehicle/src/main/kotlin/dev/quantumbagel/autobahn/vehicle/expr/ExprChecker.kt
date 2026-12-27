// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.expr.ExprProblem.Kind
import kotlin.math.abs

/**
 * The kinds of values, checked before a value is saved (vehicle/README.md, "Expressions"):
 *
 * - names are the car's readings or the user's numbers ([ExprNames]); a name that is neither is a misspelling
 *   ("unknown name 'fuel'", with the names) when it is close to one, else a user's number not given yet, which the
 *   driver must give;
 * - `+`, `-` and the comparisons need two values of one kind (two distances); `==` and `!=` also compare two gears or
 *   two flags; `and`, `or` and `not` need flags; `-x` a number;
 * - `*` and `/` allow at most one measure (a speed, a distance, a duration), and a percentage counts as a plain
 *   number there, so `full_tank_range * fuel_level / 100` is a distance ([Dimension.times], [Dimension.divide]);
 * - `min`, `max`, `clamp` and `round`'s step take numbers of one kind; `first_known` values of one kind; `round` of a
 *   measure needs a step (`round(speed, 5 mph)`), since a whole number of km/h is not a whole number of mph;
 * - a temperature is a place on a scale ([Dimension.isScale]): it is compared and given to `min`, `max`, `clamp` and
 *   `first_known`, and only a number written with its unit can be made negative (`-3 °C`); `+ - * /`, `abs` and `round`
 *   refuse it, since `5 °F` as a difference is not `5 °F` as a place.
 *
 * Every independent problem is reported once: a part that already failed does not make its parents fail again.
 */
object ExprChecker {

    /** The kind of [tree]'s value with [names], or every problem found. A tree beyond [ExprLimits] is refused whole. */
    fun check(tree: ExprNode, names: ExprNames): ExprResult<ExprType> {
        if (!ExprLimits.within(tree)) {
            return ExprResult.Failed(listOf(ExprProblem(tree.at, "That is too long or too deeply nested. Simplify it.", Kind.LIMIT)))
        }
        val problems = ArrayList<ExprProblem>()
        val type = Checking(names, problems).type(tree)
        return when {
            problems.isNotEmpty() -> ExprResult.Failed(problems)
            type == null -> ExprResult.Failed(listOf(ExprProblem(tree.at, "That can't be worked out. Check it for mistakes.", Kind.TYPE)))
            else -> ExprResult.Ok(type)
        }
    }

    private class Checking(private val names: ExprNames, private val problems: MutableList<ExprProblem>) {

        private fun problem(at: Int, words: String): ExprType? {
            problems += ExprProblem(at, words, Kind.TYPE)
            return null
        }

        fun type(node: ExprNode): ExprType? = when (node) {
            is ExprNode.Literal -> ExprType.Quantity(node.unit?.dimension ?: Dimension.NONE)
            is ExprNode.Bool -> ExprType.Flag
            is ExprNode.GearLiteral -> ExprType.Gear
            is ExprNode.Name -> names.typeOf(node.name) ?: unknownName(node)
            is ExprNode.Negate -> type(node.operand)?.let { t ->
                when {
                    t !is ExprType.Quantity -> problem(node.at, "'-' needs a number, but this is ${t.words}.")
                    t.dimension.isScale && node.operand !is ExprNode.Literal ->
                        problem(node.at, "'-' can't flip ${t.words}. Only a number written with its unit can be negative, like -3 °C.")
                    else -> t
                }
            }
            is ExprNode.Not -> type(node.operand)?.let { t ->
                if (t == ExprType.Flag) t else problem(node.at, "'not' needs a yes-or-no value, but this is ${t.words}.")
            }
            is ExprNode.Binary -> binary(node)
            is ExprNode.Call -> call(node)
        }

        private fun unknownName(node: ExprNode.Name): ExprType? {
            val name = node.name
            val badUnit = names.withUnknownUnit(name)
            problems += when {
                badUnit != null -> ExprProblem(
                    node.at,
                    "$name has the unit '${badUnit.unit}', which isn't supported. Use ${ExprUnit.SYMBOLS}, or no unit.",
                    Kind.TYPE,
                    name,
                )
                names.all.any { near(name, it) } -> ExprProblem(
                    node.at,
                    "Unknown name '$name'. The names you can use are ${names.all.joinToString(", ")}.",
                    Kind.UNKNOWN_NAME,
                    name,
                )
                else -> ExprProblem(node.at, "'$name' has no value yet. Give it a number, or use a reading from the car.", Kind.MISSING_CONSTANT, name)
            }
            return null
        }

        private fun binary(node: ExprNode.Binary): ExprType? {
            val left = type(node.left)
            val right = type(node.right)
            if (left == null || right == null) return null
            val op = "'${node.op.symbol}'"
            val pair = "${left.words} and ${right.words}"
            val here = "Here you have $pair."
            if (node.op in CALCULATIONS && (left.isScale || right.isScale)) {
                return problem(node.at, "$op can't calculate with a temperature. A temperature can only be compared, with < <= > >= == or !=. $here")
            }
            return when (node.op) {
                BinaryOp.AND, BinaryOp.OR ->
                    if (left == ExprType.Flag && right == ExprType.Flag) ExprType.Flag else problem(node.at, "$op needs two yes-or-no values. $here")
                BinaryOp.EQ, BinaryOp.NE ->
                    if (left == right) ExprType.Flag else problem(node.at, "$op needs two values of the same kind. $here${unitHint(node, left, right)}")
                BinaryOp.LT, BinaryOp.LE, BinaryOp.GT, BinaryOp.GE -> when {
                    left !is ExprType.Quantity || right !is ExprType.Quantity -> problem(node.at, "$op needs two numbers of the same kind. $here")
                    left != right -> problem(node.at, "$op needs two values of the same kind. $here${unitHint(node, left, right)}")
                    else -> ExprType.Flag
                }
                BinaryOp.PLUS, BinaryOp.MINUS -> when {
                    left !is ExprType.Quantity || right !is ExprType.Quantity -> problem(node.at, "$op needs two numbers of the same kind. $here")
                    left != right -> problem(node.at, "$op needs two values of the same kind. $here${unitHint(node, left, right)}")
                    else -> left
                }
                BinaryOp.TIMES -> when {
                    left !is ExprType.Quantity || right !is ExprType.Quantity -> problem(node.at, "$op needs two numbers. $here")
                    else -> Dimension.times(left.dimension, right.dimension)?.let { ExprType.Quantity(it) }
                        ?: problem(node.at, "$op allows only one value with a unit (a speed, a distance or a duration). $here")
                }
                BinaryOp.DIV -> when {
                    left !is ExprType.Quantity || right !is ExprType.Quantity -> problem(node.at, "$op needs two numbers. $here")
                    else -> Dimension.divide(left.dimension, right.dimension)?.let { ExprType.Quantity(it) }
                        ?: problem(node.at, "$op can divide by a plain number or a percentage, not by ${right.words}. $here")
                }
            }
        }

        /** " Try 60 mph or 60 km/h." when one side is a number written without the unit the other side has. */
        private fun unitHint(node: ExprNode.Binary, left: ExprType, right: ExprType): String {
            val bare = listOf(node.left to right, node.right to left).firstOrNull { (side, other) ->
                side is ExprNode.Literal && side.unit == null && other is ExprType.Quantity && other.dimension != Dimension.NONE
            } ?: return ""
            val literal = bare.first as ExprNode.Literal
            val dimension = (bare.second as ExprType.Quantity).dimension
            val amount = literal.amount.toBigDecimal().stripTrailingZeros().toPlainString()
            return " Try " + dimension.units.joinToString(" or ") { "$amount ${it.symbol}" } + "."
        }

        private fun call(node: ExprNode.Call): ExprType? {
            val f = node.function
            if (node.args.size < f.minArgs || node.args.size > f.maxArgs) return problem(node.at, f.usage)
            val types = node.args.map { type(it) }
            if (types.any { it == null }) return null
            val args = types.filterNotNull()
            val kinds = args.joinToString(" and ") { it.words }
            fun numbersOfOneKind(): ExprType? =
                if (args.all { it is ExprType.Quantity } && args.distinct().size == 1) args.first() else problem(node.at, "${f.usage} Here you have $kinds.")
            return when (f) {
                ExprFunction.MIN, ExprFunction.MAX, ExprFunction.CLAMP -> numbersOfOneKind()
                ExprFunction.ROUND -> {
                    val type = numbersOfOneKind() as? ExprType.Quantity ?: return null
                    if (type.dimension.isScale) return problem(node.at, "round can't take ${type.words}. It can only be compared.")
                    val dimension = type.dimension
                    if (args.size == 1 && dimension.isMeasure) {
                        problem(node.at, "Rounding ${dimension.words} needs a step, like " + dimension.units.joinToString(" or ") { "round(x, 1 ${it.symbol})" } + ".")
                    } else {
                        type
                    }
                }
                ExprFunction.ABS -> args.first().let { t ->
                    when {
                        t !is ExprType.Quantity -> problem(node.at, "${f.usage} Here you have ${t.words}.")
                        t.isScale -> problem(node.at, "${f.usage} Here you have ${t.words}, which can only be compared.")
                        else -> t
                    }
                }
                ExprFunction.FIRST_KNOWN -> if (args.distinct().size == 1) args.first() else problem(node.at, "${f.usage} Here you have $kinds.")
            }
        }
    }

    private val CALCULATIONS = setOf(BinaryOp.PLUS, BinaryOp.MINUS, BinaryOp.TIMES, BinaryOp.DIV)

    private val ExprType.isScale: Boolean get() = this is ExprType.Quantity && dimension.isScale

    /**
     * Whether [typed] looks like a misspelling of [known]: a letter or two apart, or the start or end of it (`fuel`
     * for `fuel_level`). A name far from every known one is taken for a user's number not given yet.
     */
    internal fun near(typed: String, known: String): Boolean {
        if (typed.length >= 3 && (known.startsWith(typed) || known.endsWith(typed))) return true
        val allowed = if (typed.length <= 4) 1 else 2
        return abs(typed.length - known.length) <= allowed && distance(typed, known) <= allowed
    }

    /** Edit distance (Levenshtein): names are at most 200 characters, and readings a few dozen. */
    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }
}
