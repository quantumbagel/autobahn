// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

/**
 * Runs a checked expression at one moment. Total: nothing throws, and nothing unknown becomes a number.
 *
 * - An unknown input makes everything computed from it unknown, with the input's reason; so does a division by zero
 *   ([DIVIDED_BY_ZERO]) or a result too large to hold ([TOO_LARGE]).
 * - Comparisons with an unknown value are unknown. `and`, `or` and `not` are three-valued (Kleene): `false and x` is
 *   false and `true or x` true whatever `x` is; otherwise an unknown side makes the answer unknown. A condition passes
 *   only on true.
 * - `first_known` gives the first of its values that is known (or the first one's reason when none is).
 * - Provenance: a value carries [Provenance.simulated] and [Provenance.estimate] from every input that decided it,
 *   so `false and x` carries only the false side's.
 *
 * Numbers that are equal to within a billionth of their size compare as equal, so `60 mph == 96.56064 km/h` holds
 * after conversion.
 */
object ExprEvaluator {
    /** A value whose definition cannot run (it does not check, or an input of the wrong kind was given). */
    const val CANNOT_COMPUTE: String = "Cannot compute"
    const val DIVIDED_BY_ZERO: String = "Divided by zero"
    const val TOO_LARGE: String = "Number too large"
    const val CLAMP_ENDS_REVERSED: String = "Low end above high end"
    const val STEP_NOT_ABOVE_ZERO: String = "Step not above zero"

    /** Checks [tree] against [names] first: one that does not check is unknown ([CANNOT_COMPUTE]), whatever [inputs] say. */
    fun evaluate(tree: ExprNode, names: ExprNames, inputs: ExprInputs): ExprValue {
        if (ExprChecker.check(tree, names) !is ExprResult.Ok) return ExprValue.Unknown(CANNOT_COMPUTE)
        return evaluateChecked(tree, names, inputs)
    }

    /** [evaluate] for a tree already checked against [names] ([Expression]). */
    internal fun evaluateChecked(tree: ExprNode, names: ExprNames, inputs: ExprInputs): ExprValue =
        Evaluation(names, inputs).value(tree)

    /** Whether two amounts are equal to within a billionth of the larger (and of 1, near zero). */
    internal fun same(x: Double, y: Double): Boolean = abs(x - y) <= 1e-9 * maxOf(1.0, abs(x), abs(y))

    private class Evaluation(private val names: ExprNames, private val inputs: ExprInputs) {
        /** Each reading is asked for once, so every use of a name in one evaluation sees the same moment. */
        private val read = HashMap<String, ExprValue>()

        fun value(node: ExprNode): ExprValue = when (node) {
            is ExprNode.Literal -> quantity(
                node.unit?.toBase(node.amount) ?: node.amount,
                node.unit?.dimension ?: Dimension.NONE,
                Provenance.NONE
            )

            is ExprNode.Bool -> ExprValue.Flag(node.value)
            is ExprNode.GearLiteral -> ExprValue.Gear(node.position)
            is ExprNode.Name -> name(node.name)
            // A number written with its unit is negated before it is converted: -5 °F is -20.6 °C, not 15 °C.
            is ExprNode.Negate -> if (node.operand is ExprNode.Literal) value(node.operand.copy(amount = -node.operand.amount)) else when (val v =
                value(node.operand)) {
                is ExprValue.Quantity -> if (v.dimension.isScale) cannot(v.provenance) else quantity(
                    -v.amount,
                    v.dimension,
                    v.provenance
                )

                is ExprValue.Unknown -> v
                else -> cannot(v.provenance)
            }

            is ExprNode.Not -> when (val v = value(node.operand)) {
                is ExprValue.Flag -> ExprValue.Flag(!v.on, v.provenance)
                is ExprValue.Unknown -> v
                else -> cannot(v.provenance)
            }

            is ExprNode.Binary -> binary(node)
            is ExprNode.Call -> call(node)
        }

        private fun name(name: String): ExprValue {
            val reading = names.reading(name) ?: return names.constant(name) ?: cannot(Provenance.NONE)
            val v = read.getOrPut(name) { inputs.read(name) }
            return if (v is ExprValue.Unknown || v.type == reading.type) v else cannot(v.provenance)
        }

        private fun binary(node: ExprNode.Binary): ExprValue {
            val a = value(node.left)
            val b = value(node.right)
            val p = a.provenance + b.provenance
            return when (node.op) {
                BinaryOp.AND -> logic(a, b, decides = false)
                BinaryOp.OR -> logic(a, b, decides = true)
                else -> when {
                    a is ExprValue.Unknown -> ExprValue.Unknown(a.reason, p)
                    b is ExprValue.Unknown -> ExprValue.Unknown(b.reason, p)
                    node.op.isComparison -> compare(node.op, a, b, p)
                    else -> arithmetic(node.op, a, b, p)
                }
            }
        }

        /** Kleene's `and` ([decides] false: one false side decides) and `or` ([decides] true: one true side decides). */
        private fun logic(a: ExprValue, b: ExprValue, decides: Boolean): ExprValue {
            val p = a.provenance + b.provenance
            if (a !is ExprValue.Flag && a !is ExprValue.Unknown || b !is ExprValue.Flag && b !is ExprValue.Unknown) return cannot(
                p
            )
            if (a is ExprValue.Flag && a.on == decides) return a
            if (b is ExprValue.Flag && b.on == decides) return b
            if (a is ExprValue.Flag && b is ExprValue.Flag) return ExprValue.Flag(!decides, p)
            val unknown = a as? ExprValue.Unknown ?: b as ExprValue.Unknown
            return ExprValue.Unknown(unknown.reason, p)
        }

        private fun compare(op: BinaryOp, a: ExprValue, b: ExprValue, p: Provenance): ExprValue {
            val equal = when {
                a is ExprValue.Quantity && b is ExprValue.Quantity && a.dimension == b.dimension -> same(
                    a.amount,
                    b.amount
                )

                a is ExprValue.Flag && b is ExprValue.Flag -> a.on == b.on
                a is ExprValue.Gear && b is ExprValue.Gear -> a.position == b.position
                else -> return cannot(p)
            }
            if (op == BinaryOp.EQ || op == BinaryOp.NE) return ExprValue.Flag(equal == (op == BinaryOp.EQ), p)
            if (a !is ExprValue.Quantity || b !is ExprValue.Quantity) return cannot(p)
            val below = a.amount < b.amount && !equal
            val above = a.amount > b.amount && !equal
            return ExprValue.Flag(
                when (op) {
                    BinaryOp.LT -> below
                    BinaryOp.LE -> !above
                    BinaryOp.GT -> above
                    BinaryOp.GE -> !below
                    else -> return cannot(p)
                },
                p,
            )
        }

        private fun arithmetic(op: BinaryOp, a: ExprValue, b: ExprValue, p: Provenance): ExprValue {
            if (a !is ExprValue.Quantity || b !is ExprValue.Quantity || a.dimension.isScale || b.dimension.isScale) return cannot(
                p
            )
            return when (op) {
                BinaryOp.PLUS -> if (a.dimension == b.dimension) quantity(
                    a.amount + b.amount,
                    a.dimension,
                    p
                ) else cannot(p)

                BinaryOp.MINUS -> if (a.dimension == b.dimension) quantity(
                    a.amount - b.amount,
                    a.dimension,
                    p
                ) else cannot(p)

                BinaryOp.TIMES -> Dimension.times(a.dimension, b.dimension)
                    ?.let { quantity(a.amount * b.amount, it, p) } ?: cannot(p)

                BinaryOp.DIV -> {
                    val dimension = Dimension.divide(a.dimension, b.dimension) ?: return cannot(p)
                    if (b.amount == 0.0) ExprValue.Unknown(DIVIDED_BY_ZERO, p) else quantity(
                        a.amount / b.amount,
                        dimension,
                        p
                    )
                }

                else -> cannot(p)
            }
        }

        private fun call(node: ExprNode.Call): ExprValue {
            val f = node.function
            if (node.args.size < f.minArgs || node.args.size > f.maxArgs) return cannot(Provenance.NONE)
            if (f == ExprFunction.FIRST_KNOWN) {
                var firstUnknown: ExprValue? = null
                for (arg in node.args) {
                    val v = value(arg)
                    if (v !is ExprValue.Unknown) return v
                    if (firstUnknown == null) firstUnknown = v
                }
                return firstUnknown ?: cannot(Provenance.NONE)
            }
            val values = node.args.map { value(it) }
            val p = values.fold(Provenance.NONE) { sum, v -> sum + v.provenance }
            values.firstOrNull { it is ExprValue.Unknown }
                ?.let { return ExprValue.Unknown((it as ExprValue.Unknown).reason, p) }
            val numbers = values.filterIsInstance<ExprValue.Quantity>()
            if (numbers.size != values.size || numbers.any { it.dimension != numbers[0].dimension }) return cannot(p)
            val dimension = numbers[0].dimension
            if (dimension.isScale && f != ExprFunction.MIN && f != ExprFunction.MAX && f != ExprFunction.CLAMP) return cannot(
                p
            )
            val x = numbers[0].amount
            return when (f) {
                ExprFunction.MIN -> quantity(numbers.minOf { it.amount }, dimension, p)
                ExprFunction.MAX -> quantity(numbers.maxOf { it.amount }, dimension, p)
                ExprFunction.CLAMP -> {
                    val low = numbers[1].amount
                    val high = numbers[2].amount
                    if (low > high && !same(low, high)) {
                        ExprValue.Unknown(CLAMP_ENDS_REVERSED, p)
                    } else {
                        quantity(x.coerceIn(minOf(low, high), maxOf(low, high)), dimension, p)
                    }
                }

                ExprFunction.ROUND -> {
                    val step = numbers.getOrNull(1)?.amount ?: 1.0
                    if (step <= 0.0) ExprValue.Unknown(
                        STEP_NOT_ABOVE_ZERO,
                        p
                    ) else quantity(halfAwayFromZero(x / step) * step, dimension, p)
                }

                ExprFunction.ABS -> quantity(abs(x), dimension, p)
                ExprFunction.FIRST_KNOWN -> cannot(p)
            }
        }

        /** A finite amount as a value (with -0 made 0, so it never shows as "-0"); anything else is [TOO_LARGE]. */
        private fun quantity(amount: Double, dimension: Dimension, p: Provenance): ExprValue =
            if (amount.isFinite()) ExprValue.Quantity(amount + 0.0, dimension, p) else ExprValue.Unknown(TOO_LARGE, p)

        private fun halfAwayFromZero(x: Double): Double = sign(x) * floor(abs(x) + 0.5)

        private fun cannot(p: Provenance): ExprValue = ExprValue.Unknown(CANNOT_COMPUTE, p)
    }
}
