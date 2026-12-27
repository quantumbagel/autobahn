// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition

/**
 * An expression as a tree, made only by [ExprParser] from text (so within [ExprLimits]). Every node knows where it
 * starts in the text ([at], from 0), so a problem can point at it; an operator's node is at its operator.
 */
sealed interface ExprNode {
    val at: Int

    /** The nodes directly under this one, left to right. */
    val children: List<ExprNode> get() = emptyList()

    /** A number as written, with its unit if one followed it: `450`, `60 mph`, `47 %`. */
    data class Literal(val amount: Double, val unit: ExprUnit?, override val at: Int) : ExprNode

    /** A car reading or one of the user's numbers ([ExprNames]). */
    data class Name(val name: String, override val at: Int) : ExprNode

    /** `true` or `false`. */
    data class Bool(val value: Boolean, override val at: Int) : ExprNode

    /** `park`, `reverse`, `neutral` or `drive`. */
    data class GearLiteral(val position: GearPosition, override val at: Int) : ExprNode

    /** `-x`. */
    data class Negate(val operand: ExprNode, override val at: Int) : ExprNode {
        override val children: List<ExprNode> get() = listOf(operand)
    }

    /** `not x`. */
    data class Not(val operand: ExprNode, override val at: Int) : ExprNode {
        override val children: List<ExprNode> get() = listOf(operand)
    }

    data class Binary(val op: BinaryOp, val left: ExprNode, val right: ExprNode, override val at: Int) : ExprNode {
        override val children: List<ExprNode> get() = listOf(left, right)
    }

    /** `min(a, b)`: the arguments' count is within [ExprFunction.minArgs] and [ExprFunction.maxArgs]. */
    data class Call(val function: ExprFunction, val args: List<ExprNode>, override val at: Int) : ExprNode {
        override val children: List<ExprNode> get() = args
    }
}

enum class BinaryOp(val symbol: String) {
    OR("or"),
    AND("and"),
    LT("<"),
    LE("<="),
    GT(">"),
    GE(">="),
    EQ("=="),
    NE("!="),
    PLUS("+"),
    MINUS("-"),
    TIMES("*"),
    DIV("/"),
    ;

    val isComparison: Boolean get() = this == LT || this == LE || this == GT || this == GE || this == EQ || this == NE
}

/**
 * The language's functions, a closed set.
 *
 * @param usage how it is called, for the words of a problem with its arguments.
 */
enum class ExprFunction(val wireName: String, val minArgs: Int, val maxArgs: Int, val usage: String) {
    /** The smallest of two or more numbers of one kind. */
    MIN("min", 2, ExprLimits.MAX_NODES, "min needs two or more numbers of the same kind, like min(a, b)."),

    /** The largest of two or more numbers of one kind. */
    MAX("max", 2, ExprLimits.MAX_NODES, "max needs two or more numbers of the same kind, like max(a, b)."),

    /** The value kept between a low and a high end: `clamp(x, 0 mi, 500 mi)`. */
    CLAMP("clamp", 3, 3, "clamp needs a number, then its low end and its high end, like clamp(x, low, high)."),

    /**
     * The nearest whole number (`round(x)`, for a plain number or a percentage), or the nearest multiple of a step of
     * the same kind (`round(speed, 5 mph)`, which a speed, a distance or a duration needs), halves away from zero.
     */
    ROUND("round", 1, 2, "round needs a number. A speed, distance or duration also needs a step, like round(x) or round(speed, 5 mph)."),

    /** The number without its sign. */
    ABS("abs", 1, 1, "abs needs one number, like abs(x)."),

    /** The first of its values that is known, or unknown when none is: `first_known(fuel_range, estimate)`. */
    FIRST_KNOWN("first_known", 2, ExprLimits.MAX_NODES, "first_known needs two or more values of the same kind, like first_known(a, b)."),
    ;

    companion object {
        val NAMES: List<String> = entries.map { it.wireName }

        fun of(name: String): ExprFunction? = entries.firstOrNull { it.wireName == name }
    }
}

/**
 * A problem with an expression: where ([at], a character index from 0, so an editor can mark it) and what ([words],
 * for the user and the assistant alike).
 *
 * @param name for [Kind.UNKNOWN_NAME] and [Kind.MISSING_CONSTANT], the name in question, so a tool can ask the driver
 *   for a missing number rather than guess it.
 */
data class ExprProblem(val at: Int, val words: String, val kind: Kind, val name: String? = null) {
    enum class Kind {
        /** There is no text. */
        EMPTY,

        /** The text is not an expression: an unexpected character, a missing `)`, a unit in the wrong place. */
        SYNTAX,

        /** Too long, too many parts or nested too deeply. */
        LIMIT,

        /** A name that is neither a reading nor one of the user's numbers, and looks like a misspelt one. */
        UNKNOWN_NAME,

        /** A name that is probably one of the user's numbers, not given yet: the driver must give it. */
        MISSING_CONSTANT,

        /** Values of kinds that do not go together: a distance plus a speed. */
        TYPE,
    }

    /** [words] with where, for a problem's detail: "At character 18. Unknown name 'fuel'…"; a whole-value problem without. */
    val message: String get() = if (kind == Kind.LIMIT || kind == Kind.EMPTY) words else "At character ${at + 1}. $words"
}

/** What parsing, checking or compiling gives: a [value], or every problem found (at least one). */
sealed interface ExprResult<out T> {
    data class Ok<out T>(val value: T) : ExprResult<T> {
        override val problems: List<ExprProblem> get() = emptyList()
    }

    data class Failed(override val problems: List<ExprProblem>) : ExprResult<Nothing> {
        init {
            require(problems.isNotEmpty()) { "a failure has a problem" }
        }
    }

    /** Every problem found; none when it is [Ok]. */
    val problems: List<ExprProblem>

    val valueOrNull: T? get() = (this as? Ok)?.value
}

/**
 * The language's bounds (vehicle/README.md, "Expressions"): an expression is short, small and
 * shallow, so it is cheap to check and run on every frame, and a user or an assistant can read it whole.
 */
object ExprLimits {
    /** Characters of text. */
    const val MAX_CHARS: Int = 200

    /** Nodes of the tree: every number, name, operator and call. */
    const val MAX_NODES: Int = 32

    /** Levels of the tree: a lone name is 1, `a + b` is 2. */
    const val MAX_DEPTH: Int = 8

    /**
     * Whether [tree] is within [MAX_NODES] and [MAX_DEPTH]. Walks no deeper than one level past the limit, so even a
     * tree not made by the parser cannot exhaust the stack here.
     */
    fun within(tree: ExprNode): Boolean {
        var nodes = 0
        fun walk(node: ExprNode, depth: Int): Boolean {
            nodes++
            if (depth > MAX_DEPTH || nodes > MAX_NODES) return false
            return node.children.all { walk(it, depth + 1) }
        }
        return walk(tree, 1)
    }
}
