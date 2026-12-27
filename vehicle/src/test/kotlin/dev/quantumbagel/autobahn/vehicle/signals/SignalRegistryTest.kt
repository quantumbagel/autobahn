// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalRegistryTest {
    @Test
    fun theStandardSignalsHaveStableStringIds() {
        val ids = SignalRegistry.standard().all.map { it.id.value }
        assertEquals(
            listOf(
                "speed", "gear", "parking_brake", "driving_restricted", "night", "ignition", "fuel_level", "fuel_low",
                "fuel_range", "battery_level", "outside_temp", "odometer", "trip_distance",
            ),
            ids,
        )
    }

    @Test
    fun everyRequiredKindOfSignalIsThere() {
        val registry = SignalRegistry.standard()
        mapOf(
            "speed" to ValueKind.NUMBER, "gear" to ValueKind.GEAR, "parking_brake" to ValueKind.FLAG,
            "driving_restricted" to ValueKind.FLAG, "night" to ValueKind.FLAG, "ignition" to ValueKind.FLAG,
            "fuel_level" to ValueKind.NUMBER, "battery_level" to ValueKind.NUMBER, "outside_temp" to ValueKind.NUMBER,
            "odometer" to ValueKind.NUMBER, "trip_distance" to ValueKind.NUMBER,
        ).forEach { (id, kind) -> assertEquals(id, kind, registry[SignalId(id)]!!.kind) }
        assertEquals(SignalUnit.CELSIUS, registry[Signals.OUTSIDE_TEMP]!!.unit)
        assertEquals(SignalUnit.KM, registry[Signals.ODOMETER]!!.unit)
    }

    @Test
    fun idsMustBeLowerSnakeCase() {
        listOf("", "Speed", "1speed", "has space", "a".repeat(41), "dash-ed").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { SignalId(it) }
        }
        SignalId("a".repeat(40))
    }

    @Test
    fun registeringTheSameIdOrExpressionNameTwiceIsRefused() {
        val registry = SignalRegistry.standard()
        assertThrows(IllegalArgumentException::class.java) { registry.with(registry[Signals.SPEED]!!) }
        assertThrows(IllegalArgumentException::class.java) {
            registry.with(SignalDescriptor(SignalId("velocity"), "Velocity", ValueKind.NUMBER, exprName = "speed"))
        }
    }

    @Test
    fun aSignalCanBeAddedWithOneDescriptorAndTheOriginalRegistryIsUnchanged() {
        val original = SignalRegistry.standard()
        val extended = original.with(
            SignalDescriptor(
                SignalId("coolant_temp"),
                "Coolant temperature",
                ValueKind.NUMBER,
                SignalUnit.CELSIUS
            )
        )
        assertNotNull(extended[SignalId("coolant_temp")])
        assertEquals(null, original[SignalId("coolant_temp")])
        assertEquals(original.all.size + 1, extended.all.size)
    }

    @Test
    fun valueProblemsAreSaidInWords() {
        val speed = SignalRegistry.standard()[Signals.SPEED]!!
        assertEquals(null, speed.problemWith(SignalValue.Numeric(3.0, SignalUnit.KM_PER_H)))
        assertEquals(null, speed.problemWith(SignalValue.Unknown(UnknownReason.INVALID)))
        assertTrue(speed.problemWith(SignalValue.Gear(GearPosition.PARK))!!.contains("not a gear"))
        assertTrue(speed.problemWith(SignalValue.Numeric(3.0, SignalUnit.KM))!!.contains("km/h"))
    }

    @Test
    fun aNumberMustBeFinite() {
        assertThrows(IllegalArgumentException::class.java) { SignalValue.Numeric(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { SignalValue.Numeric(Double.POSITIVE_INFINITY) }
    }
}
