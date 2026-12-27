// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VehicleTileModelTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val sim = SignalSource("sim", trusted = true, simulated = true)

    @Test
    fun withNoCarItSaysSoAndShowsUnknownNotANumber() {
        val model = VehicleTileModel.from(monitor.view(), simulatedSession = false)
        assertEquals(CarConnection.NONE, model.connection)
        assertEquals(Signals.SPEED, model.primary.id)
        assertEquals(ShownValue.Unknown(UnknownReason.MISSING), model.primary.value)
        assertNull(model.primary.provider)
        assertNull(model.primary.ageMs)
        assertEquals(ShownValue.Unknown(UnknownReason.MISSING), model.secondary.single().value)
        assertFalse(model.restricted)
    }

    @Test
    fun aFreshReadingShowsValueUnitSourceAndAge() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(46.0, SignalUnit.KM_PER_H), sim, 9_600))
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE), sim, 9_800))
        val model = VehicleTileModel.from(monitor.view(), simulatedSession = true)
        assertEquals(CarConnection.CONNECTED, model.connection)
        assertEquals(ShownValue.Number("46", "km/h"), model.primary.value)
        assertEquals("sim", model.primary.provider)
        assertEquals(true, model.primary.simulated)
        assertEquals(400L, model.primary.ageMs)
        assertEquals(ShownValue.Gear(GearPosition.DRIVE), model.secondary.single().value)
        assertEquals("driving: speed is above zero", model.decisionSummary)
    }

    @Test
    fun aStaleReadingBecomesUnknownWithTheReason() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(46.0, SignalUnit.KM_PER_H), sim, 10_000))
        clock.advance(2_001)
        val model = VehicleTileModel.from(monitor.view(), simulatedSession = true)
        assertEquals(ShownValue.Unknown(UnknownReason.STALE), model.primary.value)
        assertEquals("sim", model.primary.provider)
    }

    @Test
    fun anotherRegisteredSignalCanBeThePrimaryReading() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.OUTSIDE_TEMP, SignalValue.Numeric(4.5, SignalUnit.CELSIUS), sim, 10_000))
        val model = VehicleTileModel.from(monitor.view(), simulatedSession = true, primary = Signals.OUTSIDE_TEMP)
        assertEquals(
            ShownValue.Number(VehicleTileModel.formatAmount(4.5, Locale.getDefault()), "°C"),
            model.primary.value
        )
        assertEquals("Outside temperature", model.primary.label)
    }

    @Test
    fun numbersAreWholeOrOneDecimal() {
        assertEquals("46", VehicleTileModel.formatAmount(46.0, Locale.US))
        assertEquals("4.5", VehicleTileModel.formatAmount(4.5, Locale.US))
        assertEquals("4,5", VehicleTileModel.formatAmount(4.5, Locale.GERMANY))
    }

    @Test
    fun everyReadingOfferedCanBeTheOneShownAndAnUnknownChoiceIsTheSpeed() {
        val coolant = dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor(
            dev.quantumbagel.autobahn.vehicle.signals.SignalId("coolant_temp"), "Coolant",
            dev.quantumbagel.autobahn.vehicle.signals.ValueKind.NUMBER, SignalUnit.CELSIUS, 30_000,
        )
        val standard = monitor.view().signals.registry
        val offered = VehicleTileModel.readings(standard).map { it.id }
        assertEquals(Signals.SPEED, offered.first())
        assertTrue(offered.containsAll(listOf(Signals.GEAR, Signals.FUEL_LEVEL, Signals.OUTSIDE_TEMP, Signals.ODOMETER)))
        assertTrue("only says how to draw", Signals.NIGHT !in offered)
        for (id in offered) assertEquals(id, VehicleTileModel.from(monitor.view(), false, id).primary.id)
        assertEquals("an extension's too", coolant.id, VehicleTileModel.readings(standard.with(coolant)).last().id)
        assertEquals(Signals.SPEED, VehicleTileModel.from(monitor.view(), false, coolant.id).primary.id)
    }

    @Test
    fun readingsAreInThePersonsUnits() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(100.0, SignalUnit.KM_PER_H), sim, 10_000))
        monitor.onSample(SignalSample(Signals.OUTSIDE_TEMP, SignalValue.Numeric(4.5, SignalUnit.CELSIUS), sim, 10_000))
        fun shown(id: dev.quantumbagel.autobahn.vehicle.signals.SignalId, region: String) = VehicleTileModel.from(
            monitor.view(), false, id,
            dev.quantumbagel.autobahn.display.UnitChoice.AUTOMATIC.units(Locale.Builder().setLanguage("en").setRegion(region).build()),
        ).primary.value
        assertEquals(ShownValue.Number("62", "mph"), shown(Signals.SPEED, "US"))
        assertEquals(ShownValue.Number("62", "mph"), shown(Signals.SPEED, "GB"))
        assertEquals(ShownValue.Number("40", "°F"), shown(Signals.OUTSIDE_TEMP, "US"))
        assertEquals(ShownValue.Number("4.5", "°C"), shown(Signals.OUTSIDE_TEMP, "GB"))
        assertEquals(ShownValue.Number("100", "km/h"), shown(Signals.SPEED, "NZ"))
    }
}
