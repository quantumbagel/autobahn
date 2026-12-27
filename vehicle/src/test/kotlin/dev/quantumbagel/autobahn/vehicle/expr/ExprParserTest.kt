// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text to tree (vehicle/README.md, "Expressions"): precedence, units, functions, words for mistakes, limits. */
class ExprParserTest {

    private fun tree(text: String): ExprNode = when (val parsed = ExprParser.parse(text)) {
        is ExprResult.Ok -> parsed.value
        is ExprResult.Failed -> throw AssertionError("'$text' did not parse: ${parsed.problems}")
    }

    /** The tree with every operation in brackets, to read its shape. */
    private fun shape(text: String): String = show(tree(text))

    private fun show(node: ExprNode): String = when (node) {
        is ExprNode.Literal -> node.amount.toBigDecimal().stripTrailingZeros().toPlainString() + (node.unit?.let { " ${it.symbol}" } ?: "")
        is ExprNode.Name -> node.name
        is ExprNode.Bool -> node.value.toString()
        is ExprNode.GearLiteral -> node.position.name.lowercase()
        is ExprNode.Negate -> "(-${show(node.operand)})"
        is ExprNode.Not -> "(not ${show(node.operand)})"
        is ExprNode.Binary -> "(${show(node.left)} ${node.op.symbol} ${show(node.right)})"
        is ExprNode.Call -> "${node.function.wireName}(${node.args.joinToString(", ") { show(it) }})"
    }

    private fun problem(text: String): ExprProblem = when (val parsed = ExprParser.parse(text)) {
        is ExprResult.Ok -> throw AssertionError("'$text' parsed as ${show(parsed.value)}")
        is ExprResult.Failed -> parsed.problems.single()
    }

    @Test
    fun timesAndDivideBindTighterThanPlusAndMinusAndAllGoLeftToRight() {
        assertEquals("((1 + (2 * 3)) - (4 / 5))", shape("1 + 2 * 3 - 4 / 5"))
        assertEquals("((a - b) - c)", shape("a - b - c"))
        assertEquals("((a / b) / c)", shape("a / b / c"))
        assertEquals("((full_tank_range * fuel_level) / 100)", shape("full_tank_range * fuel_level / 100"))
        assertEquals("(a * (b + c))", shape("a * (b + c)"))
    }

    @Test
    fun comparisonsBindLooserThanSumsAndNotAndOrLooserStill() {
        assertEquals("((speed + 5 mph) > (60 mph * 2))", shape("speed + 5 mph > 60 mph * 2"))
        assertEquals("((not a) or (b and c))", shape("not a or b and c"))
        assertEquals("(((a and b) and c) or d)", shape("a and b and c or d"))
        assertEquals("(not (speed > 60 mph))", shape("not speed > 60 mph"))
        assertEquals("(not (not night))", shape("not not night"))
        assertEquals("((gear == park) and (parking_brake != false))", shape("gear == park and parking_brake != false"))
    }

    @Test
    fun unaryMinusBindsTighterThanTimesAndStacks() {
        assertEquals("((-a) * (-b))", shape("-a * -b"))
        assertEquals("(-(-5))", shape("- -5"))
        assertEquals("(2 - (-3))", shape("2 - -3"))
        assertEquals("(-(a + b))", shape("-(a + b)"))
    }

    @Test
    fun comparisonsDoNotChain() {
        val p = problem("a < b < c")
        assertEquals(6, p.at)
        assertEquals("Compare two values at a time. Write a < b and b < c, not a < b < c.", p.words)
    }

    @Test
    fun everyUnitIsReadRightAfterItsNumber() {
        val units = mapOf(
            "60 mph" to (60.0 to ExprUnit.MPH),
            "100 km/h" to (100.0 to ExprUnit.KMH),
            "100km/h" to (100.0 to ExprUnit.KMH),
            "47 %" to (47.0 to ExprUnit.PERCENT),
            "47%" to (47.0 to ExprUnit.PERCENT),
            "40 mi" to (40.0 to ExprUnit.MI),
            "1.5 mi" to (1.5 to ExprUnit.MI),
            "60 km" to (60.0 to ExprUnit.KM),
            ".5 km" to (0.5 to ExprUnit.KM),
            "15 min" to (15.0 to ExprUnit.MIN),
            "15min" to (15.0 to ExprUnit.MIN),
            "450" to (450.0 to null),
        )
        units.forEach { (text, expected) ->
            val literal = tree(text) as ExprNode.Literal
            assertEquals(text, expected, literal.amount to literal.unit)
        }
        assertEquals("(fuel_level < 20 %)", shape("fuel_level < 20%"))
        assertEquals("min(15 min, trip_minutes)", shape("min(15 min, trip_minutes)"))
    }

    @Test
    fun kmPerHourIsOneUnitOnlyWithoutSpaces() {
        // With spaces it is a division by a name `h`, which the checker refuses as unknown.
        assertEquals("(100 km / h)", shape("100 km / h"))
        assertEquals("(100 km / h)", shape("100 km /h"))
        assertEquals("100 km/h", shape("100 km/h"))
    }

    @Test
    fun functionsTakeTheirNumberOfValues() {
        assertEquals("min(a, b, c)", shape("min(a, b, c)"))
        assertEquals("clamp(x, 0 mi, 500 mi)", shape("clamp(x, 0 mi, 500 mi)"))
        assertEquals("round(x)", shape("round(x)"))
        assertEquals("round(speed, 5 mph)", shape("round(speed, 5 mph)"))
        assertEquals("abs((a - b))", shape("abs(a - b)"))
        assertEquals("first_known(fuel_range, ((full_tank_range * fuel_level) / 100))", shape("first_known(fuel_range, full_tank_range * fuel_level / 100)"))
        assertEquals(ExprFunction.MIN.usage, problem("min(a)").words)
        assertEquals(ExprFunction.MAX.usage, problem("max()").words)
        assertEquals(ExprFunction.CLAMP.usage, problem("clamp(a, b)").words)
        assertEquals(ExprFunction.ROUND.usage, problem("round(a, b, c)").words)
        assertEquals(ExprFunction.ABS.usage, problem("abs(a, b)").words)
        assertEquals(ExprFunction.FIRST_KNOWN.usage, problem("first_known(a)").words)
    }

    @Test
    fun gearsAndFlagsAreWords() {
        assertEquals(ExprNode.GearLiteral(GearPosition.PARK, 8), (tree("gear == park") as ExprNode.Binary).right)
        listOf("park", "reverse", "neutral", "drive").forEach { word ->
            assertEquals(GearPosition.valueOf(word.uppercase()), (tree(word) as ExprNode.GearLiteral).position)
        }
        assertEquals(ExprNode.Bool(true, 0), tree("true"))
        assertEquals(ExprNode.Bool(false, 0), tree("false"))
    }

    @Test
    fun everyNodeKnowsWhereItStarts() {
        val sum = tree("trip_km + speed") as ExprNode.Binary
        assertEquals(listOf(8, 0, 10), listOf(sum.at, sum.left.at, sum.right.at))
        val call = tree("  max(a, b)") as ExprNode.Call
        assertEquals(listOf(2, 6, 9), listOf(call.at) + call.args.map { it.at })
    }

    @Test
    fun mistakesAreSaidInWordsWithWhereTheyAre() {
        val cases = listOf(
            "speed = 60 mph" to (6 to "Use == to compare two values."),
            "(speed + 1" to (10 to "Add a ')' to close the '(' at character 1."),
            "speed +" to (7 to "The end comes too soon. Write a value after the last operator."),
            "1 + )" to (4 to "Write a value here instead of ')'."),
            "speed)" to (5 to "This ')' has no '(' before it. Remove it or add the '('."),
            "speed speed" to (6 to "Add an operator, such as + or and, before 'speed'."),
            "min(a b)" to (6 to "Add ',' between the values of min( or a ')' to close it. It opens at character 4."),
            "sqrt(speed)" to (0 to "'sqrt' isn't a function. The functions are min, max, clamp, round, abs, first_known."),
            "min + 1" to (0 to "min is a function. ${ExprFunction.MIN.usage}"),
            "60 mpg" to (3 to "'mpg' isn't a unit. Use one of mph, km/h, %, mi, km, min, °C, °F, or add an operator before it."),
            "speed > mph" to (8 to "'mph' is a unit. Write it right after a number, such as 60 mph."),
            "fuel_level %" to (11 to "'%' is a unit. Write it right after a number, such as 20 %."),
            "5." to (1 to "Write digits after the '.', such as 2.5."),
            "night && fuel_low" to (6 to "Write and instead of '&'."),
            "night || fuel_low" to (6 to "Write or instead of '|'."),
            "!night" to (0 to "Use != to compare two values, or write not."),
            "speed × 2" to (6 to "Write * to multiply."),
            "and night" to (0 to "Write a value before 'and'."),
            "fuel_level > é" to (13 to "'é' isn't allowed here. Use names, numbers, units, brackets, commas and these operators: + - * / < <= > >= == != and or."),
            "night, fuel_low" to (5 to "A comma only separates the values of a function, as in min(a, b)."),
        )
        cases.forEach { (text, expected) ->
            val p = problem(text)
            assertEquals(text, expected, p.at to p.words)
            assertEquals(text, ExprProblem.Kind.SYNTAX, p.kind)
            assertEquals(text, "At character ${expected.first + 1}. ${expected.second}", p.message)
        }
    }

    @Test
    fun anEmptyValueSaysWhatToWrite() {
        listOf("", "   ").forEach { text ->
            assertEquals("Nothing is written yet. Try something like fuel_level.", problem(text).words)
        }
    }

    @Test
    fun beyondTheLimitsTheValueIsRefusedWithWords() {
        val long = "speed" + " ".repeat(196)
        assertEquals(201, long.length)
        val tooLong = problem(long)
        assertEquals(ExprProblem.Kind.LIMIT, tooLong.kind)
        assertEquals("That is 201 characters. Shorten it to 200 or fewer.", tooLong.message)
        tree("speed" + " ".repeat(195))

        val ones = { n: Int -> "min(" + List(n) { "1" }.joinToString(", ") + ")" }
        tree(ones(31))
        val tooMany = problem(ones(32))
        assertEquals(ExprProblem.Kind.LIMIT, tooMany.kind)
        assertEquals("That has 33 parts. Use 32 or fewer. Each number, name, operator and function counts as one.", tooMany.message)

        tree(List(8) { "1" }.joinToString(" + "))
        val tooDeep = problem(List(9) { "1" }.joinToString(" + "))
        assertEquals("That is 9 levels deep. Simplify it to 8 levels or fewer.", tooDeep.message)
        assertEquals("That is 9 levels deep. Simplify it to 8 levels or fewer.", problem("-".repeat(8) + "1").words)
        // Brackets are not levels.
        tree("(".repeat(40) + "1" + ")".repeat(40))
    }

    @Test
    fun theLimitsAreTheDocumentsAndTheDesigns() {
        assertEquals(200, ExprLimits.MAX_CHARS)
        assertEquals(32, ExprLimits.MAX_NODES)
        assertEquals(8, ExprLimits.MAX_DEPTH)
        assertTrue(ExprLimits.within(tree("full_tank_range * fuel_level / 100")))
    }
}
