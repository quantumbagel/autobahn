// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.expr.Dimension
import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprResult
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.expr.ExprValue
import dev.quantumbagel.autobahn.vehicle.expr.Expression
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expression language over live signals: units, unknown with a reason, three-valued conditions. */
class VehicleExprInputsTest {
    private val rig = Rig().also { it.connect() }
    private val names = ExprNames.of(rig.registry)

    private fun eval(text: String): ExprValue {
        val compiled = Expression.compile(text, names)
        val expression = (compiled as? ExprResult.Ok)?.value ?: throw AssertionError("'$text': ${compiled.problems}")
        return expression.evaluate(VehicleExprInputs(rig.monitor.view()))
    }

    @Test
    fun everyRegisteredSignalIsAReadableNameAndIsParkedIsToo() {
        assertEquals(
            rig.registry.all.map { it.exprName } + "is_parked",
            names.readings.map { it.name },
        )
    }

    @Test
    fun aSpeedInKilometresPerHourComparesWithMilesPerHour() {
        rig.speed(100.0)
        assertEquals(ExprValue.Flag(true), eval("speed > 60 mph"))
        assertEquals(ExprValue.Flag(false), eval("speed > 65 mph"))
        assertEquals(ExprValue.Flag(true), eval("speed == 100 km/h"))
    }

    @Test
    fun unknownSignalsGiveUnknownWithTheReasonNeverANumber() {
        val missing = eval("speed < 5 km/h") as ExprValue.Unknown
        assertEquals("no speed data yet", missing.reason)
        rig.speed(0.0)
        assertEquals(ExprValue.Flag(true), eval("speed < 5 km/h"))
        rig.advance(4_200)
        val stale = eval("speed < 5 km/h") as ExprValue.Unknown
        assertEquals("speed is too old, last seen 4.2 s ago", stale.reason)
    }

    @Test
    fun aSourceThatSaysUnknownIsUnknown() {
        rig.gearNotReported()
        val value = eval("gear == park") as ExprValue.Unknown
        assertEquals("gear isn't reported by this car", value.reason)
    }

    @Test
    fun anUnknownOperandMakesAConditionNotSatisfiedButFalseOrTrueStillDecides() {
        rig.speed(50.0)
        // night is unknown: or/and are three-valued.
        assertEquals(ExprValue.Flag(true), eval("night or speed > 10 km/h"))
        assertEquals(ExprValue.Flag(false), eval("night and speed < 10 km/h"))
        assertTrue(eval("night and speed > 10 km/h") is ExprValue.Unknown)
        assertTrue(eval("not night") is ExprValue.Unknown)
    }

    @Test
    fun gearsAndFlagsAndPercentagesAreTyped() {
        rig.gear(GearPosition.DRIVE)
        rig.brake(false)
        rig.put(Signals.FUEL_LEVEL, SignalValue.Numeric(47.0, SignalUnit.PERCENT))
        assertEquals(ExprValue.Flag(true), eval("gear == drive and not parking_brake and fuel_level < 50 %"))
        val fuel = eval("fuel_level") as ExprValue.Quantity
        assertEquals(Dimension.PERCENT, fuel.dimension)
        assertEquals(47.0, fuel.amountIn(ExprUnit.PERCENT)!!, 1e-9)
    }

    @Test
    fun isParkedFollowsTheDrivingPolicyAndIsAlwaysKnown() {
        assertEquals(ExprValue.Flag(false), eval("is_parked"))
        rig.gear(GearPosition.PARK)
        assertEquals(ExprValue.Flag(true), eval("is_parked"))
        rig.speed(3.0)
        assertEquals(ExprValue.Flag(false), eval("is_parked"))
    }

    @Test
    fun simulatedSourcesAreMarkedOnTheValue() {
        rig.speed(10.0, SignalSource.synthetic())
        val value = eval("speed") as ExprValue.Quantity
        assertTrue(value.provenance.simulated)
        rig.advance(10_000)
        rig.speed(10.0, CAR)
        assertTrue(!(eval("speed") as ExprValue.Quantity).provenance.simulated)
    }

    @Test
    fun aNameThatIsNotARegisteredSignalDoesNotCompile() {
        val result = Expression.compile("fuel > 20 %", names)
        assertTrue(result is ExprResult.Failed)
        assertTrue(result.problems.single().message.contains("Unknown name 'fuel'"))
    }

    @Test
    fun evaluationIsBoundedByTheLanguageLimits() {
        val big = List(40) { "speed" }.joinToString(" + ")
        val result = Expression.compile(big, names)
        assertTrue(result is ExprResult.Failed)
        assertEquals(dev.quantumbagel.autobahn.vehicle.expr.ExprProblem.Kind.LIMIT, result.problems.single().kind)
    }
}
