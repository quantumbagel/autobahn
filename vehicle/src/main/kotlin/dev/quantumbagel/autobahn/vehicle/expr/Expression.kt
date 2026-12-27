// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

/**
 * An expression ready to run: its [text] parsed within [ExprLimits] ([ExprParser]) and checked against the names it
 * may use ([ExprChecker]), with the kind of value it gives ([type]). The one way in for automation conditions:
 *
 * ```kotlin
 * val names = ExprNames.of(registry, listOf(ExprConstant("tank_size", 55.0, "km")))
 * val range = Expression.compile("tank_size * fuel_level / 100", names).valueOrNull
 * range?.evaluate(inputs)  // ExprValue.Quantity(..., DISTANCE, estimate) or Unknown("fuel_level is stale ...")
 * ```
 */
class Expression private constructor(
    val text: String,
    val tree: ExprNode,
    val type: ExprType,
    private val names: ExprNames
) {

    /** The car readings it reads, by name, in the order they appear. */
    val readings: Set<String>

    /** The user's numbers it uses, by name, in the order they appear. */
    val constants: Set<String>

    init {
        val used = LinkedHashSet<String>()
        fun walk(node: ExprNode) {
            if (node is ExprNode.Name) used += node.name
            node.children.forEach(::walk)
        }
        walk(tree)
        readings = used.filterTo(LinkedHashSet()) { names.reading(it) != null }
        constants = used - readings
    }

    /** Its value now, from [inputs] and the user's numbers it was compiled with. Never throws. */
    fun evaluate(inputs: ExprInputs): ExprValue = ExprEvaluator.evaluateChecked(tree, names, inputs)

    override fun toString(): String = "Expression($text: ${type.words})"

    companion object {
        /** [text] checked against [names], or every problem found (the first syntax problem, or all kind problems). */
        fun compile(text: String, names: ExprNames): ExprResult<Expression> {
            val tree = when (val parsed = ExprParser.parse(text)) {
                is ExprResult.Ok -> parsed.value
                is ExprResult.Failed -> return parsed
            }
            return when (val checked = ExprChecker.check(tree, names)) {
                is ExprResult.Ok -> ExprResult.Ok(Expression(text, tree, checked.value, names))
                is ExprResult.Failed -> checked
            }
        }
    }
}
