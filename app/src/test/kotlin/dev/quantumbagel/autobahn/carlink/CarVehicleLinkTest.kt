// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarVehicleLinkTest {
    private val clock = ManualClock(1_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)

    private fun restricted(): Boolean = monitor.recheck().decision.restricted

    @Test
    fun sensorBatchesBecomeTrustedHeadUnitSamplesInVehicleUnits() {
        val batch = SensorBatch(
            speedE3 = listOf(1_000, -12_500), // newest wins; negative is reversing
            gear = listOf(SensorBatch.GEAR_PARK, SensorBatch.GEAR_REVERSE),
            parkingBrake = listOf(true),
            nightMode = listOf(false),
            drivingStatus = listOf(31),
        )
        val samples = CarSignals.samples(batch, atMs = 777).associateBy { it.id }
        assertEquals(SignalValue.Numeric(45.0, SignalUnit.KM_PER_H), samples.getValue(Signals.SPEED).value)
        assertEquals(SignalValue.Gear(GearPosition.REVERSE), samples.getValue(Signals.GEAR).value)
        assertEquals(SignalValue.Flag(true), samples.getValue(Signals.PARKING_BRAKE).value)
        assertEquals(SignalValue.Flag(true), samples.getValue(Signals.DRIVING_RESTRICTED).value)
        assertEquals(SignalValue.Flag(false), samples.getValue(Signals.NIGHT).value)
        assertTrue("nothing was said about fuel", Signals.FUEL_LEVEL !in samples)
        samples.values.forEach {
            assertEquals(777L, it.observedAtMs)
            assertTrue("${it.id} must come from a trusted head unit", it.source.trusted)
            assertEquals("head-unit", it.source.provider)
            assertFalse(it.source.simulated)
        }
        assertTrue(CarSignals.samples(SensorBatch(), 0).isEmpty())
    }

    @Test
    fun gearCodesFollowTheProtocolAndUnknownCodesAreNeverPark() {
        assertEquals(SignalValue.Gear(GearPosition.NEUTRAL), CarSignals.gear(SensorBatch.GEAR_NEUTRAL))
        assertEquals(SignalValue.Gear(GearPosition.DRIVE), CarSignals.gear(SensorBatch.GEAR_DRIVE))
        (1..10).forEach { assertEquals(SignalValue.Gear(GearPosition.DRIVE), CarSignals.gear(it)) }
        assertEquals(SignalValue.Unknown(UnknownReason.INVALID), CarSignals.gear(55))
        assertEquals(SignalValue.Unknown(UnknownReason.INVALID), CarSignals.gear(-1))
    }

    @Test
    fun aCarSessionIsRestrictedUntilParkIsVerifiedAndADropNeverUnlocksIt() {
        assertFalse("no car: off trip", restricted())
        val link = CarVehicleLink({ monitor }, "car-1", clock)

        // Connected, nothing proves Park yet.
        link.up()
        assertEquals(LinkState.Connected("car-1"), monitor.linkState)
        assertTrue(restricted())

        // Verified Park from the trusted head unit.
        link.onBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        assertTrue(monitor.recheck().decision is DrivingDecision.VerifiedPark)
        assertFalse(restricted())

        // Moving.
        clock.advance(500)
        link.onBatch(SensorBatch(speedE3 = listOf(8_000), gear = listOf(SensorBatch.GEAR_DRIVE)), clock.nowMs())
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), monitor.recheck().decision)
        assertTrue(restricted())

        // Parked again, then the link drops while the car surface may still be up: no longer Park.
        clock.advance(500)
        link.onBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        assertFalse(restricted())
        link.down()
        assertEquals(LinkState.Lost("car-1"), monitor.linkState)
        assertTrue(restricted())

        // A late batch after the drop changes nothing; time passing does not either.
        link.onBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        clock.advance(60_000)
        link.refresh()
        assertTrue(restricted())

        // Only the released surface returns to off-trip.
        link.released()
        assertEquals(LinkState.NoCar, monitor.linkState)
        assertEquals(DrivingDecision.OffTrip, monitor.recheck().decision)
        assertFalse(restricted())

        // A released link is finished: it cannot come back up.
        link.up()
        assertEquals(LinkState.NoCar, monitor.linkState)
    }

    @Test
    fun staleHeadUnitDataTurnsVerifiedParkBackIntoRestricted() {
        val link = CarVehicleLink({ monitor }, "car-2", clock)
        link.up()
        link.onBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        assertFalse(restricted())
        clock.advance(2_001)
        link.refresh()
        assertTrue("a gear older than its freshness limit is not Park", restricted())
    }
}
