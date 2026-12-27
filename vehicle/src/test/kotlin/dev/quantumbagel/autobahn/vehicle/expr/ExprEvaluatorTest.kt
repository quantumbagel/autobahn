// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Running an expression (vehicle/README.md, "Expressions"): units, unknown through every operator and
 * function, three-valued logic, division by zero, the functions, and provenance.
 */
class ExprEvaluatorTest {

    private val constants = listOf(
        ExprConstant("full_tank_range", 450.0, "mi"),
        ExprConstant("big", 1e300),
    )

    private fun compiled(text: String): Expression = when (val result = Expression.compile(text, testNames(constants))) {
        is ExprResult.Ok -> result.value
        is ExprResult.Failed -> throw AssertionError("'$text': ${result.problems}")
    }

    private fun eval(text: String, vararg readings: Pair<String, ExprValue>): ExprValue =
        compiled(text).evaluate(ExprInputs.of(mapOf(*readings), missing = NO_FUEL))

    private fun amount(value: ExprValue, unit: ExprUnit): Double =
        (value as? ExprValue.Quantity)?.amountIn(unit) ?: throw AssertionError("not ${unit.dimension.words}: $value")

    private fun percent(x: Double, p: Provenance = Provenance.NONE) = ExprValue.Quantity(x, Dimension.PERCENT, p)

    private fun km(x: Double, p: Provenance = Provenance.NONE) = ExprValue.Quantity(x, Dimension.DISTANCE, p)

    private fun kmh(x: Double, p: Provenance = Provenance.NONE) = ExprValue.Quantity(x, Dimension.SPEED, p)

    private val on = ExprValue.Flag(true)
    private val off = ExprValue.Flag(false)
    private val unknown = ExprValue.Unknown(NO_FUEL)

    @Test
    fun theRangeExampleIsTwoHundredElevenAndAHalfMilesAndAnEstimate() {
        val range = eval("full_tank_range * fuel_level / 100", "fuel_level" to percent(47.0))
        assertEquals(211.5, amount(range, ExprUnit.MI), 1e-9)
        assertEquals(340.376, amount(range, ExprUnit.KM), 1e-3)
        assertEquals(Provenance(simulated = false, estimate = true), range.provenance)
        assertEquals(setOf("fuel_level"), compiled("full_tank_range * fuel_level / 100").readings)
        assertEquals(setOf("full_tank_range"), compiled("full_tank_range * fuel_level / 100").constants)
    }

    @Test
    fun numbersAreKeptInOneUnitPerDimension() {
        assertEquals(on, eval("60 mph == 96.56064 km/h"))
        assertEquals(2.609344, amount(eval("1 mi + 1 km"), ExprUnit.KM), 1e-12)
        assertEquals(on, eval("speed > 60 mph", "speed" to kmh(100.0)))
        assertEquals(off, eval("speed > 65 mph", "speed" to kmh(100.0)))
        assertEquals(90.0, amount(eval("trip_minutes + 30 min", "trip_minutes" to ExprValue.Quantity(60.0, Dimension.DURATION)), ExprUnit.MIN), 0.0)
    }

    @Test
    fun comparisonsAgreeWithEachOtherAtTheirEdges() {
        val mile = "trip_km" to km(1.609344)
        assertEquals(
            listOf(off, on, off, on, on, off),
            listOf("<", "<=", ">", ">=", "==", "!=").map { op -> eval("trip_km $op 1 mi", mile) },
        )
        assertEquals(on, eval("gear == park", "gear" to ExprValue.Gear(GearPosition.PARK)))
        assertEquals(on, eval("gear != drive", "gear" to ExprValue.Gear(GearPosition.PARK)))
        assertEquals(on, eval("night == fuel_low", "night" to on, "fuel_low" to on))
    }

    @Test
    fun anUnknownInputMakesEveryOperatorAndFunctionUnknownWithItsReason() {
        val texts = listOf(
            "-fuel_level", "fuel_level + 1 %", "1 % - fuel_level", "fuel_level * 2", "2 * fuel_level", "fuel_level / 2",
            "2 / fuel_level", "fuel_level < 5 %", "fuel_level <= 5 %", "5 % > fuel_level", "fuel_level >= 5 %",
            "fuel_level == 5 %", "fuel_level != 5 %", "min(fuel_level, 5 %)", "max(5 %, fuel_level)",
            "clamp(fuel_level, 0 %, 9 %)", "clamp(5 %, fuel_level, 9 %)", "clamp(5 %, 0 %, fuel_level)",
            "round(fuel_level)", "round(fuel_level, 5 %)", "round(5 %, fuel_level)", "abs(fuel_level)", "not fuel_low",
            "gear == park", "night != true", "first_known(fuel_level, fuel_level * 2)", "full_tank_range * fuel_level / 100",
        )
        texts.forEach { text ->
            val value = compiled(text).evaluate(ExprInputs.none(NO_FUEL))
            assertTrue("$text gave $value", value is ExprValue.Unknown)
            assertEquals(text, NO_FUEL, (value as ExprValue.Unknown).reason)
        }
    }

    @Test
    fun andOrAndNotAreThreeValued() {
        val values = mapOf("T" to on, "F" to off, "U" to unknown)
        // Kleene's tables: rows are night, columns fuel_low (T, F, U).
        val and = mapOf("T" to "TFU", "F" to "FFF", "U" to "UFU")
        val or = mapOf("T" to "TTT", "F" to "TFU", "U" to "TUU")
        fun letter(v: ExprValue): String = when (v) {
            on -> "T"
            off -> "F"
            is ExprValue.Unknown -> "U"
            else -> "?"
        }
        for ((a, row) in values) {
            val readings = { b: ExprValue -> arrayOf("night" to row, "fuel_low" to b).filter { it.second != unknown }.toTypedArray() }
            assertEquals("$a and …", and.getValue(a), values.values.joinToString("") { b -> letter(eval("night and fuel_low", *readings(b))) })
            assertEquals("$a or …", or.getValue(a), values.values.joinToString("") { b -> letter(eval("night or fuel_low", *readings(b))) })
        }
        assertEquals(off, eval("not night", "night" to on))
        assertEquals(on, eval("not night", "night" to off))
        assertEquals(unknown, eval("not night"))
        // A condition passes only on true: unknown under not is still unknown, never true.
        assertEquals(unknown, eval("not not night"))
        assertEquals(unknown, eval("not (speed > 60 mph)"))
    }

    @Test
    fun divisionByZeroIsUnknownNeverAHugeNumber() {
        val zero = ExprValue.Unknown(ExprEvaluator.DIVIDED_BY_ZERO)
        assertEquals(zero, eval("trip_km / 0", "trip_km" to km(5.0)))
        // An unknown input says its own reason first.
        assertEquals(unknown, eval("trip_km / 0"))
        assertEquals(zero, eval("0 / 0"))
        assertEquals(zero, eval("trip_km / (fuel_level - fuel_level)", "trip_km" to km(5.0), "fuel_level" to percent(3.0)))
        assertEquals(zero, eval("100 / fuel_level", "fuel_level" to percent(0.0)))
    }

    @Test
    fun aResultTooLargeToHoldIsUnknown() {
        assertEquals(ExprValue.Unknown(ExprEvaluator.TOO_LARGE, Provenance.ESTIMATE), eval("big * big"))
        assertEquals(ExprValue.Unknown(ExprEvaluator.TOO_LARGE, Provenance.ESTIMATE), eval("big * 1000000000 - big"))
        assertEquals(ExprValue.Flag(true, Provenance.ESTIMATE), eval("big * 0 == 0"))
    }

    @Test
    fun firstKnownTakesTheFirstValueThatIsKnown() {
        assertEquals(30.0, amount(eval("first_known(speed, 30 mph)"), ExprUnit.MPH), 1e-9)
        assertEquals(50.0, amount(eval("first_known(speed, 30 mph)", "speed" to kmh(50.0)), ExprUnit.KMH), 0.0)
        assertEquals(unknown, eval("first_known(speed, speed * 2)"))
        assertEquals(ExprValue.Gear(GearPosition.PARK), eval("first_known(gear, park)"))
        // Its provenance is the chosen value's.
        assertEquals(Provenance.ESTIMATE, eval("first_known(trip_km, full_tank_range)").provenance)
        assertEquals(Provenance.NONE, eval("first_known(trip_km, full_tank_range)", "trip_km" to km(3.0)).provenance)
    }

    @Test
    fun clampKeepsAValueBetweenItsEnds() {
        val clamp = { x: Double -> amount(eval("clamp(trip_km, 0 km, 10 km)", "trip_km" to km(x)), ExprUnit.KM) }
        assertEquals(listOf(0.0, 5.0, 10.0), listOf(clamp(-1.0), clamp(5.0), clamp(12.0)))
        assertEquals(ExprValue.Unknown(ExprEvaluator.CLAMP_ENDS_REVERSED), eval("clamp(trip_km, 10 km, 0 km)", "trip_km" to km(3.0)))
        assertEquals(3.0, amount(eval("clamp(trip_km, 3 km, 3 km)", "trip_km" to km(9.0)), ExprUnit.KM), 0.0)
    }

    @Test
    fun roundGoesToTheNearestWholeOrStepWithHalvesAwayFromZero() {
        assertEquals(48.0, amount(eval("round(fuel_level)", "fuel_level" to percent(47.5)), ExprUnit.PERCENT), 0.0)
        assertEquals(-48.0, amount(eval("round(-fuel_level)", "fuel_level" to percent(47.5)), ExprUnit.PERCENT), 0.0)
        assertEquals(47.0, amount(eval("round(fuel_level)", "fuel_level" to percent(47.4)), ExprUnit.PERCENT), 0.0)
        assertEquals(60.0, amount(eval("round(speed, 5 mph)", "speed" to kmh(100.0)), ExprUnit.MPH), 1e-9)
        assertEquals(50.0, amount(eval("round(fuel_level, 25 %)", "fuel_level" to percent(47.0)), ExprUnit.PERCENT), 0.0)
        assertEquals(ExprValue.Unknown(ExprEvaluator.STEP_NOT_ABOVE_ZERO), eval("round(fuel_level, 0 %)", "fuel_level" to percent(47.0)))
        assertEquals(ExprValue.Unknown(ExprEvaluator.STEP_NOT_ABOVE_ZERO), eval("round(fuel_level, -5 %)", "fuel_level" to percent(47.0)))
    }

    @Test
    fun minMaxAndAbsWorkInOneUnit() {
        val trip = "trip_km" to km(10.0)
        assertEquals(8.04672, amount(eval("min(trip_km, 5 mi)", trip), ExprUnit.KM), 1e-9)
        assertEquals(10.0, amount(eval("max(trip_km, 5 mi, 2 km)", trip), ExprUnit.KM), 0.0)
        assertEquals(10.0, amount(eval("abs(trip_km - 20 km)", trip), ExprUnit.KM), 0.0)
        assertEquals("0 is 0, never -0", "0.0", amount(eval("-(trip_km * 0)", trip), ExprUnit.KM).toString())
    }

    @Test
    fun valuesSayWhetherTheyAreSimulatedOrAnEstimate() {
        val simulated = Provenance.SIMULATED
        assertEquals(simulated, eval("speed * 2", "speed" to kmh(50.0, simulated)).provenance)
        assertEquals(simulated, eval("speed + 1 km/h > 3 mph", "speed" to kmh(50.0, simulated)).provenance)
        assertEquals(Provenance.ESTIMATE, eval("trip_km + full_tank_range", "trip_km" to km(1.0)).provenance)
        assertEquals(Provenance(simulated = true, estimate = true), eval("trip_km + full_tank_range", "trip_km" to km(1.0, simulated)).provenance)
        assertEquals(Provenance.NONE, eval("42").provenance)
        // Only what decided the answer: false decides "and" alone, true decides "or".
        val simulatedOn = ExprValue.Flag(true, simulated)
        assertEquals(ExprValue.Flag(false), eval("false and night", "night" to simulatedOn))
        assertEquals(ExprValue.Flag(true), eval("night or true", "night" to ExprValue.Flag(false, simulated)))
        assertEquals(ExprValue.Flag(true, simulated), eval("night and fuel_low", "night" to simulatedOn, "fuel_low" to on))
    }

    @Test
    fun aReadingOfTheWrongKindIsUnknownNeverANumber() {
        val cannot = ExprValue.Unknown(ExprEvaluator.CANNOT_COMPUTE)
        assertEquals(cannot, eval("speed > 5 mph", "speed" to on))
        assertEquals(cannot, eval("speed * 2", "speed" to km(5.0)))
        assertEquals(cannot, eval("gear == park", "gear" to percent(5.0)))
    }

    @Test
    fun eachReadingIsAskedForOnceSoOneEvaluationSeesOneMoment() {
        var asked = 0
        var speed = 10.0
        val inputs = ExprInputs { name ->
            asked++
            if (name == "speed") kmh(speed++) else ExprValue.Unknown(NO_FUEL)
        }
        assertEquals(off, compiled("speed != speed").evaluate(inputs))
        assertEquals(1, asked)
    }

    @Test
    fun aTreeThatDoesNotCheckIsUnknownWhenRunDirectly() {
        val tree = (ExprParser.parse("trip_km + speed") as ExprResult.Ok).value
        val value = ExprEvaluator.evaluate(tree, testNames(), ExprInputs.of(mapOf("trip_km" to km(1.0), "speed" to kmh(1.0))))
        assertEquals(ExprValue.Unknown(ExprEvaluator.CANNOT_COMPUTE), value)
        assertFalse(value.known)
    }

    private companion object {
        const val NO_FUEL = "No fuel reading"
    }
}
