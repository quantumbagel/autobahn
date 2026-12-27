// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.expr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The kinds of values, checked before a value is saved: each rule, and the words of each problem. */
class ExprCheckerTest {

    private val constants = listOf(
        ExprConstant("full_tank_range", 450.0, "mi"),
        ExprConstant("reserve", 5.0),
        ExprConstant("tank_pct", 20.0, "%"),
    )

    private fun type(text: String, given: List<ExprConstant> = constants): ExprType? = Expression.compile(text, testNames(given)).valueOrNull?.type

    private fun problems(text: String, given: List<ExprConstant> = constants): List<ExprProblem> = Expression.compile(text, testNames(given)).problems

    private fun words(text: String, given: List<ExprConstant> = constants): String = problems(text, given).single().words

    private val speed = ExprType.Quantity(Dimension.SPEED)
    private val distance = ExprType.Quantity(Dimension.DISTANCE)
    private val duration = ExprType.Quantity(Dimension.DURATION)
    private val percent = ExprType.Quantity(Dimension.PERCENT)
    private val plain = ExprType.Quantity(Dimension.NONE)
    private val temperature = ExprType.Quantity(Dimension.TEMPERATURE)

    @Test
    fun theCarsReadingsHaveTheirKinds() {
        val expected = mapOf(
            "speed" to speed,
            "fuel_level" to percent,
            // The car's own range on its fuel (vehicle.fuel.range, km).
            "fuel_range" to distance,
            "fuel_low" to ExprType.Flag,
            "gear" to ExprType.Gear,
            "parking_brake" to ExprType.Flag,
            "night" to ExprType.Flag,
            "trip_minutes" to duration,
            "trip_km" to distance,
            "is_parked" to ExprType.Flag,
            // vehicle.rpm: whole rpm, a plain number (there is nothing to convert it to).
            "rpm" to plain,
            // vehicle.odometer (km) and vehicle.temp.outside (°C): both convert to the phone's units.
            "odometer" to distance,
            "outside_temp" to temperature,
            // From an OBD-II adapter: the coolant in °C as the outside air is, the battery in volts as a plain number.
            "coolant_temp" to temperature,
            "battery_voltage" to plain,
        )
        assertEquals(expected.keys.toList(), TestNames.READINGS.map { it.name })
        expected.forEach { (name, kind) -> assertEquals(name, kind, type(name)) }
    }

    @Test
    fun theUsersNumbersTakeTheirKindFromTheirUnit() {
        assertEquals(distance, type("full_tank_range"))
        assertEquals(plain, type("reserve"))
        assertEquals(percent, type("tank_pct"))
        assertEquals(speed, type("x", listOf(ExprConstant("x", 1.0, "km/h"))))
        assertEquals(duration, type("x", listOf(ExprConstant("x", 1.0, "min"))))
    }

    @Test
    fun theRangeExampleIsADistance() {
        assertEquals(distance, type("full_tank_range * fuel_level / 100"))
        assertEquals(distance, type("fuel_level / 100 * full_tank_range"))
        assertEquals(distance, type("first_known(full_tank_range * fuel_level / 100, 0 mi)"))
    }

    @Test
    fun plusMinusAndComparisonsNeedTwoValuesOfOneKind() {
        assertEquals(distance, type("trip_km + 5 mi - 2 km"))
        assertEquals(ExprType.Flag, type("trip_minutes >= 30 min"))
        assertEquals(ExprType.Flag, type("speed <= 60 mph"))

        val p = problems("trip_km + speed").single()
        assertEquals(8 to ExprProblem.Kind.TYPE, p.at to p.kind)
        assertEquals("'+' needs two values of the same kind. Here you have a distance and a speed.", p.words)
        assertEquals("At character 9. '+' needs two values of the same kind. Here you have a distance and a speed.", p.message)

        assertEquals("'-' needs two values of the same kind. Here you have a duration and a plain number. Try 5 min.", words("trip_minutes - 5"))
        assertEquals("'>' needs two values of the same kind. Here you have a speed and a plain number. Try 60 mph or 60 km/h.", words("speed > 60"))
        assertEquals("'<' needs two values of the same kind. Here you have a plain number and a percentage. Try 20 %.", words("20 < fuel_level"))
        assertEquals("'+' needs two values of the same kind. Here you have a percentage and a plain number. Try 5.5 %.", words("fuel_level + 5.5"))
        assertEquals("'<' needs two numbers of the same kind. Here you have a gear and a gear.", words("gear < drive"))
        assertEquals("'+' needs two numbers of the same kind. Here you have a yes-or-no value and a yes-or-no value.", words("night + night"))
    }

    @Test
    fun equalityAlsoComparesTwoGearsOrTwoFlags() {
        assertEquals(ExprType.Flag, type("gear == park"))
        assertEquals(ExprType.Flag, type("night != fuel_low"))
        assertEquals(ExprType.Flag, type("trip_km == 0 km"))
        assertEquals("'==' needs two values of the same kind. Here you have a gear and a plain number.", words("gear == 1"))
        assertEquals("'!=' needs two values of the same kind. Here you have a gear and a yes-or-no value.", words("gear != true"))
    }

    @Test
    fun andOrAndNotNeedYesOrNoValuesAndMinusANumber() {
        assertEquals(ExprType.Flag, type("is_parked and not night or fuel_low"))
        assertEquals("'and' needs two yes-or-no values. Here you have a speed and a yes-or-no value.", words("speed and night"))
        assertEquals("'or' needs two yes-or-no values. Here you have a yes-or-no value and a gear.", words("night or gear"))
        assertEquals("'not' needs a yes-or-no value, but this is a gear.", words("not gear"))
        assertEquals("'-' needs a number, but this is a yes-or-no value.", words("-night"))
        assertEquals(speed, type("-speed"))
    }

    @Test
    fun timesAndDivideAllowAtMostOneMeasure() {
        assertEquals(speed, type("speed * 2"))
        assertEquals(speed, type("2 * speed"))
        assertEquals(distance, type("trip_km / 2"))
        assertEquals(plain, type("reserve * 3 / 2"))
        assertEquals(
            "'*' allows only one value with a unit (a speed, a distance or a duration). Here you have a speed and a duration.",
            words("speed * trip_minutes"),
        )
        assertEquals("'/' can divide by a plain number or a percentage, not by a duration. Here you have a distance and a duration.", words("trip_km / trip_minutes"))
        assertEquals("'/' can divide by a plain number or a percentage, not by a speed. Here you have a plain number and a speed.", words("100 / speed"))
        assertEquals("'*' needs two numbers. Here you have a gear and a plain number.", words("gear * 2"))
    }

    @Test
    fun aPercentageActsAsAPlainNumberInTimesAndDivide() {
        assertEquals(distance, type("full_tank_range * fuel_level"))
        assertEquals(distance, type("fuel_level * full_tank_range"))
        assertEquals(distance, type("trip_km / fuel_level"))
        assertEquals(speed, type("speed * tank_pct / 100"))
        // Scaled by a plain number it stays a percentage; of a percentage, or divided into one, it is a plain number.
        assertEquals(percent, type("fuel_level * 2"))
        assertEquals(percent, type("fuel_level / 2"))
        assertEquals(plain, type("fuel_level * fuel_level"))
        assertEquals(plain, type("fuel_level / tank_pct"))
        assertEquals(plain, type("100 / fuel_level"))
        assertEquals(ExprType.Flag, type("fuel_level / 2 < tank_pct"))
    }

    @Test
    fun functionsTakeNumbersOfOneKind() {
        assertEquals(distance, type("min(trip_km, 5 mi, full_tank_range)"))
        assertEquals(speed, type("max(speed, 5 km/h)"))
        assertEquals(percent, type("clamp(fuel_level, 0 %, 100 %)"))
        assertEquals(percent, type("round(fuel_level)"))
        assertEquals(plain, type("round(reserve)"))
        assertEquals(speed, type("round(speed, 5 mph)"))
        assertEquals(distance, type("abs(trip_km - 10 km)"))
        assertEquals(ExprType.Gear, type("first_known(gear, park)"))
        assertEquals(ExprType.Flag, type("first_known(is_parked, false)"))
        assertEquals(speed, type("first_known(speed, 0 mph)"))

        assertEquals("${ExprFunction.MAX.usage} Here you have a speed and a distance.", words("max(speed, 5 km)"))
        assertEquals("${ExprFunction.CLAMP.usage} Here you have a percentage and a percentage and a plain number.", words("clamp(fuel_level, 0 %, 100)"))
        assertEquals("${ExprFunction.ROUND.usage} Here you have a speed and a plain number.", words("round(speed, 5)"))
        assertEquals("Rounding a speed needs a step, like round(x, 1 mph) or round(x, 1 km/h).", words("round(speed)"))
        assertEquals("Rounding a distance needs a step, like round(x, 1 mi) or round(x, 1 km).", words("round(full_tank_range)"))
        assertEquals("${ExprFunction.ABS.usage} Here you have a yes-or-no value.", words("abs(night)"))
        assertEquals("${ExprFunction.FIRST_KNOWN.usage} Here you have a speed and a yes-or-no value.", words("first_known(speed, night)"))
    }

    @Test
    fun aNameCloseToAKnownOneIsAMisspellingAndTheNamesAreListed() {
        val names = "speed, fuel_level, fuel_range, fuel_low, gear, parking_brake, night, trip_minutes, trip_km, is_parked, rpm, odometer, outside_temp, coolant_temp, battery_voltage, full_tank_range, reserve, tank_pct"
        val p = problems("full_tank_range * fuel / 100").single()
        assertEquals(ExprProblem(18, "Unknown name 'fuel'. The names you can use are $names.", ExprProblem.Kind.UNKNOWN_NAME, "fuel"), p)
        listOf("sped", "fuel_lvl", "gears", "trip", "range", "tank").forEach { typo ->
            assertEquals(typo, ExprProblem.Kind.UNKNOWN_NAME, problems("$typo == $typo").first().kind)
        }
    }

    @Test
    fun aNameFarFromEveryKnownOneIsANumberTheDriverMustGive() {
        val p = problems("full_tank_range * fuel_level / 100", given = emptyList()).single()
        assertEquals(ExprProblem.Kind.MISSING_CONSTANT, p.kind)
        assertEquals("full_tank_range", p.name)
        assertEquals("'full_tank_range' has no value yet. Give it a number, or use a reading from the car.", p.words)
        assertEquals("At character 1. 'full_tank_range' has no value yet. Give it a number, or use a reading from the car.", p.message)
        assertEquals(ExprProblem.Kind.MISSING_CONSTANT, problems("speed > speed_limit").single().kind)
    }

    @Test
    fun aNumberWithAUnitTheLanguageDoesNotKnowCannotBeUsed() {
        val p = problems("tank / 2", listOf(ExprConstant("tank", 12.0, "gal"))).single()
        assertEquals("tank has the unit 'gal', which isn't supported. Use mph, km/h, %, mi, km, min, °C, °F, or no unit.", p.words)
        assertEquals("tank", p.name)
    }

    @Test
    fun aReadingsNameAlwaysMeansTheReading() {
        assertEquals(speed, type("speed", listOf(ExprConstant("speed", 5.0))))
        assertNull(testNames(listOf(ExprConstant("speed", 5.0))).constant("speed"))
        assertEquals("'speed' is already the name of a reading. Give your number another name.", testNames().reservedWhy("speed"))
        assertEquals("'min' is a function. Give your number another name.", testNames().reservedWhy("min"))
        assertEquals("'km' is a unit. Give your number another name.", testNames().reservedWhy("km"))
        assertEquals("'park' is a gear. Give your number another name.", testNames().reservedWhy("park"))
        assertEquals("'and' is a reserved word. Give your number another name.", testNames().reservedWhy("and"))
        assertNull(testNames().reservedWhy("full_tank_range"))
    }

    @Test
    fun eachIndependentProblemIsReportedOnceAndItsParentsAreQuiet() {
        val found = problems("(trip_km + speed) * 2 + (night and 5)")
        assertEquals(
            listOf(9 to "'+' needs two values of the same kind. Here you have a distance and a speed.", 31 to "'and' needs two yes-or-no values. Here you have a yes-or-no value and a plain number."),
            found.map { it.at to it.words },
        )
    }

    @Test
    fun aHandBuiltTreeBeyondTheLimitsIsRefusedNotWalked() {
        var deep: ExprNode = ExprNode.Name("speed", 0)
        repeat(10_000) { deep = ExprNode.Negate(deep, 0) }
        val result = ExprChecker.check(deep, testNames())
        assertEquals(ExprProblem.Kind.LIMIT, result.problems.single().kind)
        assertEquals(ExprProblem.Kind.TYPE, ExprChecker.check(ExprNode.Call(ExprFunction.ABS, emptyList(), 0), testNames()).problems.single().kind)
    }
}
