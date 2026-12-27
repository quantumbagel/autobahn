// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The language is total and honest on any input (seeded, so every run checks the same thousands of cases):
 *
 * - nothing throws, for any tree, any text and any readings;
 * - unknown never decides an answer: when a value is known with some readings unknown, every way of filling those
 *   readings in gives the same value (Kleene's logic is sound; `first_known` is left out, since choosing the first known
 *   value is its purpose);
 * - unknown never yields a number: a number computed from a reading is unknown when the reading is.
 */
class ExprPropertiesTest {

    private val constants = listOf(
        ExprConstant("full_tank_range", 450.0, "mi"),
        ExprConstant("reserve", 5.0),
        ExprConstant("huge", 1e300),
        ExprConstant("top_speed", 180.0, "km/h"),
    )
    private val names = testNames(constants)

    private val amounts = listOf(0.0, 1.0, 0.5, 3.0, 47.0, 100.0, 1e-300, 1e300)

    private val quantityTypes = Dimension.entries.map { ExprType.Quantity(it) }
    private val allTypes: List<ExprType> = quantityTypes + ExprType.Flag + ExprType.Gear

    private fun namesOf(type: ExprType): List<String> = names.all.filter { names.typeOf(it) == type }

    // ------------------------------------------------------------------ trees of a wanted kind

    /** A tree of kind [want] that checks (most of the time within the limits; callers filter). */
    private fun typed(r: Random, want: ExprType, depth: Int): ExprNode {
        val leaf = depth >= ExprLimits.MAX_DEPTH || r.nextInt(10) < 2 + depth
        val next = depth + 1
        return when (want) {
            ExprType.Flag -> if (leaf) {
                if (r.nextBoolean()) ExprNode.Bool(r.nextBoolean(), 0) else ExprNode.Name(namesOf(ExprType.Flag).random(r), 0)
            } else {
                when (r.nextInt(6)) {
                    0 -> ExprNode.Not(typed(r, ExprType.Flag, next), 0)
                    1, 2 -> ExprNode.Binary(listOf(BinaryOp.AND, BinaryOp.OR).random(r), typed(r, want, next), typed(r, want, next), 0)
                    3 -> {
                        val kind = quantityTypes.random(r)
                        val op = listOf(BinaryOp.LT, BinaryOp.LE, BinaryOp.GT, BinaryOp.GE, BinaryOp.EQ, BinaryOp.NE).random(r)
                        ExprNode.Binary(op, typed(r, kind, next), typed(r, kind, next), 0)
                    }
                    4 -> {
                        val kind = listOf(ExprType.Gear, ExprType.Flag).random(r)
                        ExprNode.Binary(listOf(BinaryOp.EQ, BinaryOp.NE).random(r), typed(r, kind, next), typed(r, kind, next), 0)
                    }
                    else -> ExprNode.Call(ExprFunction.FIRST_KNOWN, List(2) { typed(r, want, next) }, 0)
                }
            }
            ExprType.Gear -> if (leaf || r.nextBoolean()) {
                if (r.nextBoolean()) ExprNode.GearLiteral(GearPosition.entries.random(r), 0) else ExprNode.Name("gear", 0)
            } else {
                ExprNode.Call(ExprFunction.FIRST_KNOWN, List(2) { typed(r, want, next) }, 0)
            }
            is ExprType.Quantity -> if (leaf) quantityLeaf(r, want.dimension) else quantityNode(r, want.dimension, next)
        }
    }

    private fun quantityLeaf(r: Random, dimension: Dimension): ExprNode {
        val named = namesOf(ExprType.Quantity(dimension))
        if (named.isNotEmpty() && r.nextInt(3) > 0) return ExprNode.Name(named.random(r), 0)
        return ExprNode.Literal(amounts.random(r), dimension.units.randomOrNull(r), 0)
    }

    private fun quantityNode(r: Random, d: Dimension, next: Int): ExprNode {
        fun q(dimension: Dimension) = typed(r, ExprType.Quantity(dimension), next)
        val scale = listOf(Dimension.NONE, Dimension.PERCENT)
        // A temperature is a place on a scale: only a number written with its unit is negated, and nothing is calculated.
        if (d.isScale) {
            return when (r.nextInt(4)) {
                0 -> ExprNode.Negate(ExprNode.Literal(amounts.random(r), d.units.random(r), 0), 0)
                1 -> ExprNode.Call(listOf(ExprFunction.MIN, ExprFunction.MAX).random(r), List(2 + r.nextInt(2)) { q(d) }, 0)
                2 -> ExprNode.Call(ExprFunction.CLAMP, List(3) { q(d) }, 0)
                else -> ExprNode.Call(ExprFunction.FIRST_KNOWN, List(2) { q(d) }, 0)
            }
        }
        return when (r.nextInt(8)) {
            0 -> ExprNode.Negate(q(d), 0)
            1 -> ExprNode.Binary(listOf(BinaryOp.PLUS, BinaryOp.MINUS).random(r), q(d), q(d), 0)
            2 -> {
                // a * b of kind d, by Dimension.times.
                val pairs = Dimension.entries.flatMap { a -> Dimension.entries.map { b -> a to b } }.filter { (a, b) -> Dimension.times(a, b) == d }
                val (a, b) = pairs.random(r)
                ExprNode.Binary(BinaryOp.TIMES, q(a), q(b), 0)
            }
            3 -> {
                val pairs = Dimension.entries.flatMap { a -> scale.map { b -> a to b } }.filter { (a, b) -> Dimension.divide(a, b) == d }
                val (a, b) = pairs.random(r)
                ExprNode.Binary(BinaryOp.DIV, q(a), q(b), 0)
            }
            4 -> ExprNode.Call(listOf(ExprFunction.MIN, ExprFunction.MAX).random(r), List(2 + r.nextInt(2)) { q(d) }, 0)
            5 -> ExprNode.Call(ExprFunction.CLAMP, List(3) { q(d) }, 0)
            6 -> ExprNode.Call(ExprFunction.ROUND, if (d.isMeasure || r.nextBoolean()) listOf(q(d), q(d)) else listOf(q(d)), 0)
            else -> if (r.nextBoolean()) ExprNode.Call(ExprFunction.ABS, listOf(q(d)), 0) else ExprNode.Call(ExprFunction.FIRST_KNOWN, List(2) { q(d) }, 0)
        }
    }

    // ------------------------------------------------------------------ any tree at all

    private fun anyTree(r: Random, depth: Int): ExprNode {
        if (depth >= ExprLimits.MAX_DEPTH + 1 || r.nextInt(10) < 2 + depth) {
            return when (r.nextInt(5)) {
                0 -> ExprNode.Literal(amounts.random(r), (listOf<ExprUnit?>(null) + ExprUnit.entries).random(r), 0)
                1 -> ExprNode.Bool(r.nextBoolean(), 0)
                2 -> ExprNode.GearLiteral(GearPosition.entries.random(r), 0)
                else -> ExprNode.Name((names.all + "nope").random(r), 0)
            }
        }
        val next = depth + 1
        return when (r.nextInt(5)) {
            0 -> ExprNode.Negate(anyTree(r, next), 0)
            1 -> ExprNode.Not(anyTree(r, next), 0)
            2, 3 -> ExprNode.Binary(BinaryOp.entries.random(r), anyTree(r, next), anyTree(r, next), 0)
            // Any number of arguments, even ones the parser never allows.
            else -> ExprNode.Call(ExprFunction.entries.random(r), List(r.nextInt(5)) { anyTree(r, next) }, 0)
        }
    }

    // ------------------------------------------------------------------ readings

    private fun known(r: Random, type: ExprType): ExprValue {
        val provenance = if (r.nextInt(4) == 0) Provenance.SIMULATED else Provenance.NONE
        return when (type) {
            is ExprType.Quantity -> ExprValue.Quantity(amounts.random(r) * (if (r.nextBoolean()) 1 else -1), type.dimension, provenance)
            ExprType.Flag -> ExprValue.Flag(r.nextBoolean(), provenance)
            ExprType.Gear -> ExprValue.Gear(GearPosition.entries.random(r), provenance)
        }
    }

    /** Each reading known (of its kind), unknown, or now and then of the wrong kind. */
    private fun readings(r: Random): Map<String, ExprValue> = names.readings.associate { reading ->
        reading.name to when (r.nextInt(7)) {
            0, 1, 2 -> ExprValue.Unknown("No ${reading.name}")
            3 -> known(r, allTypes.random(r))
            else -> known(r, reading.type)
        }
    }

    private fun filledIn(r: Random, given: Map<String, ExprValue>): Map<String, ExprValue> = given.mapValues { (name, value) ->
        if (value is ExprValue.Unknown) known(r, names.reading(name)!!.type) else value
    }

    private fun ExprNode.uses(function: ExprFunction): Boolean = this is ExprNode.Call && this.function == function || children.any { it.uses(function) }

    private fun ExprNode.readsAny(): Boolean = this is ExprNode.Name && names.reading(name) != null || children.any { it.readsAny() }

    /** The same answer, wherever it came from. */
    private fun sameAnswer(a: ExprValue, b: ExprValue): Boolean = when {
        a is ExprValue.Quantity && b is ExprValue.Quantity -> a.dimension == b.dimension && a.amount == b.amount
        a is ExprValue.Flag && b is ExprValue.Flag -> a.on == b.on
        a is ExprValue.Gear && b is ExprValue.Gear -> a.position == b.position
        else -> false
    }

    @Test
    fun unknownNeverDecidesAnAnswerAndNeverBecomesANumber() {
        val r = Random(20261205)
        var trees = 0
        var knownWithUnknownInputs = 0
        var numbersFromUnknown = 0
        while (trees < 3_000) {
            val want = allTypes.random(r)
            val tree = typed(r, want, 1)
            if (!ExprLimits.within(tree)) continue
            trees++
            assertEquals("$tree", ExprResult.Ok(want), ExprChecker.check(tree, names))

            val given = readings(r)
            val value = ExprEvaluator.evaluate(tree, names, ExprInputs.of(given))
            if (value.known) assertEquals("$tree", want, value.type) else assertTrue((value as ExprValue.Unknown).reason.isNotBlank())

            if (tree.uses(ExprFunction.FIRST_KNOWN)) continue
            if (value.known && given.values.any { it is ExprValue.Unknown }) {
                knownWithUnknownInputs++
                repeat(4) {
                    val again = ExprEvaluator.evaluate(tree, names, ExprInputs.of(filledIn(r, given)))
                    assertTrue("$tree gave $value with $given, then $again", sameAnswer(value, again))
                }
            }
            if (want is ExprType.Quantity && tree.readsAny()) {
                numbersFromUnknown++
                val nothing = ExprEvaluator.evaluate(tree, names, ExprInputs.none())
                assertTrue("$tree gave $nothing with no readings", nothing is ExprValue.Unknown)
            }
        }
        // The generator reaches the cases the properties are about.
        assertTrue("known with unknown inputs: $knownWithUnknownInputs", knownWithUnknownInputs > 200)
        assertTrue("numbers from readings: $numbersFromUnknown", numbersFromUnknown > 200)
    }

    @Test
    fun anyTreeWithAnyReadingsGivesAValueAndNeverThrows() {
        val r = Random(7)
        var checked = 0
        repeat(5_000) {
            val tree = anyTree(r, 1)
            val result = ExprChecker.check(tree, names)
            val value = ExprEvaluator.evaluate(tree, names, ExprInputs.of(readings(r)))
            if (result is ExprResult.Ok) checked++ else assertEquals("$tree", ExprValue.Unknown(ExprEvaluator.CANNOT_COMPUTE), value)
            if (value is ExprValue.Quantity) assertTrue(value.amount.isFinite())
            result.problems.forEach { assertTrue(it.words.isNotBlank()) }
        }
        assertTrue("trees that checked: $checked", checked > 300)
    }

    @Test
    fun anyTextParsesOrSaysWhereItWentWrongAndNeverThrows() {
        val r = Random(42)
        val vocabulary = names.readings.map { it.name } + constants.map { it.name } + ExprFunction.NAMES + ExprNames.KEYWORDS +
            ExprNames.GEARS.keys + ExprUnit.entries.map { it.symbol } + BinaryOp.entries.map { it.symbol } +
            listOf("(", ")", "(", ")", ",", "0", "1", "47", "0.5", ".5", "5.", "1e5", "9".repeat(40), "fuel", "h", "/", "=", "!", "&", "é", "×", "😀", "\t", "\n")
        var parsed = 0
        var compiled = 0
        repeat(6_000) {
            val text = List(1 + r.nextInt(if (r.nextInt(20) == 0) 120 else 14)) { vocabulary.random(r) }
                .joinToString("") { it + if (r.nextBoolean()) " " else "" }
            val result = ExprParser.parse(text)
            result.problems.forEach { p ->
                assertTrue("$text: ${p.at}", p.at in 0..text.length)
                assertTrue(p.words.isNotBlank() && p.message.isNotBlank())
            }
            if (result is ExprResult.Ok) {
                parsed++
                assertTrue(ExprLimits.within(result.value))
                val expression = Expression.compile(text, testNames(constants)).valueOrNull ?: return@repeat
                compiled++
                expression.evaluate(ExprInputs.of(readings(r)))
            }
        }
        assertTrue("parsed: $parsed", parsed > 150)
        assertTrue("compiled: $compiled", compiled > 50)
    }

    /** [node] as text, every operation in brackets. */
    private fun print(node: ExprNode): String = when (node) {
        is ExprNode.Literal -> node.amount.toBigDecimal().stripTrailingZeros().toPlainString() + (node.unit?.let { " ${it.symbol}" } ?: "")
        is ExprNode.Name -> node.name
        is ExprNode.Bool -> node.value.toString()
        is ExprNode.GearLiteral -> node.position.name.lowercase()
        is ExprNode.Negate -> "(-${print(node.operand)})"
        is ExprNode.Not -> "(not ${print(node.operand)})"
        is ExprNode.Binary -> "(${print(node.left)} ${node.op.symbol} ${print(node.right)})"
        is ExprNode.Call -> "${node.function.wireName}(${node.args.joinToString(", ") { print(it) }})"
    }

    @Test
    fun aTreeWrittenOutReadsBackAsTheSameTreeAndValue() {
        val r = Random(11)
        var trees = 0
        while (trees < 2_000) {
            val want = allTypes.random(r)
            val tree = typed(r, want, 1)
            val text = print(tree)
            if (!ExprLimits.within(tree) || text.length > ExprLimits.MAX_CHARS) continue
            trees++
            val back = Expression.compile(text, testNames(constants)).valueOrNull ?: throw AssertionError("'$text': ${Expression.compile(text, testNames(constants)).problems}")
            assertEquals(text, print(back.tree))
            assertEquals(want, back.type)
            val given = ExprInputs.of(readings(r))
            assertEquals(text, ExprEvaluator.evaluate(tree, names, given), back.evaluate(given))
        }
    }

    @Test
    fun anyCharactersAtAllAreRefusedInWords() {
        val r = Random(3)
        val alphabet = "abcxyz_019.,()+-*/<>=!%&| \t\néü×😀\u0000\uD800"
        repeat(3_000) {
            val text = String(CharArray(r.nextInt(230)) { alphabet[r.nextInt(alphabet.length)] })
            ExprParser.parse(text).problems.forEach { assertTrue(it.at in 0..text.length && it.words.isNotBlank()) }
        }
    }
}
