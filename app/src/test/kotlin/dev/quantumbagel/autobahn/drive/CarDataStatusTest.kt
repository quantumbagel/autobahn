// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.vehicle.policy.InMemoryGearDeliveryStore
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason
import dev.quantumbagel.autobahn.vehicle.policy.VehicleSensor
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The explanation's car-data fields as the Car screen page and the vehicle tile word them. */
class CarDataStatusTest {
    private val clock = ManualClock(100_000)
    private val monitor = DrivingMonitor(
        SignalStore(SignalRegistry.standard(), clock),
        clock,
        gearDelivery = GearDeliveryResolver(InMemoryGearDeliveryStore()),
    )
    private val car = SignalSource.headUnit()

    private fun parkAndZeroSpeed() {
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(GearPosition.PARK), car, clock.nowMs()))
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(0.0, SignalUnit.KM_PER_H), car, clock.nowMs()))
    }

    @Test
    fun aConnectedCarWithNothingYetSaysSoAndThatMovementCannotBeSeen() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        assertEquals(
            listOf(CarDataLine.MovementNotObservable, CarDataLine.NoDataYet),
            CarDataPresenter.lines(monitor.recheck().gear),
        )
    }

    @Test
    fun aLostChannelIsTheOnlyLineAndTheTileSaysIt() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        parkAndZeroSpeed()
        monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED, null, clock.nowMs())
        val g = monitor.recheck().gear
        assertEquals(listOf(CarDataLine.SensorsLost(SensorLossReason.CHANNEL_CLOSED)), CarDataPresenter.lines(g))
        val tile = VehicleTileModel.from(monitor.view(), simulatedSession = false)
        assertEquals(CarDataLine.SensorsLost(SensorLossReason.CHANNEL_CLOSED), tile.gear!!.carDataHeadline)
        assertTrue(tile.restricted)
    }

    @Test
    fun aCarWhoseSpeedStopsLosesItsHoldAtTheLimitAndTheTileSaysWhy() {
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED), clock.nowMs())
        parkAndZeroSpeed()
        clock.advance(1_000)
        monitor.onLinkAlive(clock.nowMs())
        val fresh = monitor.recheck().gear
        assertEquals(listOf(CarDataLine.LastData(1_000)), CarDataPresenter.lines(fresh))
        assertNull(CarDataPresenter.headline(fresh))
        // Link liveness only, no car data: held for the default 10 s, then not, and the headline says why.
        repeat(20) {
            clock.advance(500)
            monitor.onLinkAlive(clock.nowMs())
        }
        val stale = monitor.recheck()
        assertTrue(stale.decision.restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, stale.gear.hold)
        assertEquals(CarDataLine.HoldEnded(stale.gear.hold, stale.gear.sentence), CarDataPresenter.headline(stale.gear))
        val tile = VehicleTileModel.from(monitor.view(), simulatedSession = false)
        assertTrue(tile.restricted)
        assertEquals(CarDataLine.HoldEnded(stale.gear.hold, stale.gear.sentence), tile.gear!!.carDataHeadline)
    }

    @Test
    fun aQuietCarIsSaidPlainlyOnlyUnderALimitAboveThirtySeconds() {
        GearSettings(monitor).let { s ->
            monitor.identifyCar("acme/roadster/2026"); s.setMovementWithin(
            "acme/roadster/2026",
            60_000
        )
        }
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED), clock.nowMs())
        parkAndZeroSpeed()
        repeat(80) {
            clock.advance(500)
            monitor.onLinkAlive(clock.nowMs())
        }
        val quiet = monitor.recheck().gear
        assertTrue(quiet.held)
        assertEquals(CarDataLine.Quiet(40_000), CarDataPresenter.headline(quiet))
    }

    @Test
    fun theMovementLimitIsAlwaysOnAndOnlyItsLengthCanBeChosen() {
        val settings = GearSettings(monitor)
        monitor.identifyCar("acme/roadster/2026")
        assertEquals("the default", 10_000L, settings.view("acme/roadster/2026").movementWithinMs)
        assertTrue(!settings.setMovementWithin(null, 30_000))
        assertTrue("there is no off", !settings.setMovementWithin("acme/roadster/2026", Long.MAX_VALUE))
        assertTrue(!settings.setMovementWithin("acme/roadster/2026", 2_000))
        monitor.onLink(LinkEvent.LinkUp("s"))
        monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED), clock.nowMs())
        parkAndZeroSpeed()
        repeat(30) {
            clock.advance(500)
            monitor.onLinkAlive(clock.nowMs())
        }
        assertTrue("15 s without speed > 10 s: not held", monitor.recheck().decision.restricted)
        assertTrue(settings.setMovementWithin("acme/roadster/2026", 30_000))
        assertEquals(30_000L, settings.view("acme/roadster/2026").movementWithinMs)
        assertTrue("a wider limit never revives a lapsed hold", monitor.recheck().decision.restricted)
        parkAndZeroSpeed() // a new Park report gets the new limit
        repeat(40) {
            clock.advance(500)
            monitor.onLinkAlive(clock.nowMs())
        }
        assertTrue("20 s < 30 s", monitor.recheck().gear.held)
        assertTrue(settings.setMovementWithin("acme/roadster/2026", null))
        assertEquals(10_000L, settings.view("acme/roadster/2026").movementWithinMs)
        assertTrue("a narrower limit applies at once", monitor.recheck().decision.restricted)
    }
}
