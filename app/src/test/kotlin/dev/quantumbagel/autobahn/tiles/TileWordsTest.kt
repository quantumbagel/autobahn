// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.drive.ShownValue
import dev.quantumbagel.autobahn.drive.VehicleTileModel
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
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

/** What a tile says at a glance, and what it says only once. */
class TileWordsTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val car = SignalSource("head unit", trusted = true, simulated = false)

    private fun send(id: SignalId, value: SignalValue) = monitor.onSample(SignalSample(id, value, car, clock.nowMs()))

    private fun model(reading: SignalId = Signals.SPEED, simulated: Boolean = false) =
        VehicleTileModel.from(monitor.view(), simulated, reading)

    private fun lowFuel(level: Double? = 6.0) {
        monitor.onLink(LinkEvent.LinkUp("s"))
        level?.let { send(Signals.FUEL_LEVEL, SignalValue.Numeric(it, SignalUnit.PERCENT)) }
        send(Signals.FUEL_LOW, SignalValue.Flag(true))
    }

    @Test
    fun lowFuelIsSaidWhateverTheTileShowsAndWithOrWithoutALevel() {
        lowFuel()
        for (reading in listOf(Signals.SPEED, Signals.GEAR, Signals.FUEL_LEVEL, Signals.OUTSIDE_TEMP)) {
            assertEquals("$reading", VehicleStatus.LOW_FUEL, vehicleStatus(model(reading)))
        }
        val fuel = model(Signals.FUEL_LEVEL)
        assertTrue("as the main reading", fuel.warnsAt(fuel.primary))
        val gear = model(Signals.GEAR)
        assertTrue("beside the gear", gear.warnsAt(gear.secondary.first()))
        val speed = model()
        assertFalse("the speed is not low", speed.warnsAt(speed.primary))
    }

    @Test
    fun aCarThatSendsOnlyTheWarningIsHeardToo() {
        lowFuel(level = null)
        assertEquals(VehicleStatus.LOW_FUEL, vehicleStatus(model()))
        send(Signals.FUEL_LOW, SignalValue.Flag(false))
        assertNull(vehicleStatus(model()))
    }

    @Test
    fun oldDataAndASimulatedCarComeBeforeTheFuel() {
        lowFuel()
        assertEquals(VehicleStatus.SIMULATED, vehicleStatus(model(simulated = true)))
        monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED, atMs = clock.nowMs())
        assertEquals(VehicleStatus.DATA_STOPPED, vehicleStatus(model(simulated = true)))
        assertEquals(VehicleStatus.DATA_STOPPED, vehicleStatus(model()))
    }

    @Test
    fun aMissingValueIsNotYetNotNowOrNever() {
        assertEquals(R.string.unknown_missing, unknownReason(UnknownReason.MISSING))
        assertEquals(R.string.unknown_not_reported, unknownReason(UnknownReason.NOT_REPORTED))
        for (reason in UnknownReason.entries - setOf(UnknownReason.MISSING, UnknownReason.NOT_REPORTED)) {
            assertEquals(reason.name, R.string.unknown_now, unknownReason(reason))
        }
    }

    @Test
    fun theTripSaysOnceThatTheCarSendsNoneAndOnlyWhenItSaidSo() {
        val never = ShownValue.Unknown(UnknownReason.NOT_REPORTED)
        val notYet = ShownValue.Unknown(UnknownReason.MISSING)
        val km = ShownValue.Number("42", "km")
        assertTrue(sendsNoTrip(never, never))
        for ((distance, odometer) in listOf(never to km, km to never, never to notYet, notYet to notYet)) {
            assertFalse("$distance $odometer", sendsNoTrip(distance, odometer))
        }
    }

    @Test
    fun somethingWithoutATitleGoesByItsAppAndTheAppIsSaidOnce() {
        assertEquals("Song" to "Band  \u00b7  Radio", creditLines("Song", "Band", "Radio"))
        assertEquals("Song" to "Radio", creditLines("Song", null, "Radio"))
        assertEquals("Radio" to "Band", creditLines(null, "Band", "Radio"))
        assertEquals("Radio" to null, creditLines(null, null, "Radio"))
    }
}
