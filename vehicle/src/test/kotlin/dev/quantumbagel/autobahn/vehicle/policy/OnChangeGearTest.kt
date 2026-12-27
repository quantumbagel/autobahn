// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The per-car option for a gear that is reported only when it changes. Off unless a profile turns it on. */
class OnChangeGearTest {
    private class Car(profile: VehicleProfile) {
        val clock = ManualClock(10_000)
        val store = SignalStore(SignalRegistry.standard(), clock)
        val monitor = DrivingMonitor(store, clock, profile = profile)

        fun connect(session: String = "s1"): LinkState {
            val state = monitor.onLink(LinkEvent.LinkUp(session))
            // The car says it provides speed and driving status: movement is observable (the rule under test elsewhere).
            monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS))
            return state
        }

        fun gear(p: GearPosition, source: SignalSource = CAR) =
            monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(p), source, clock.nowMs()))

        fun speed(kmh: Double) = monitor.onSample(
            SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), CAR, clock.nowMs()),
        )

        fun restricted(on: Boolean) =
            monitor.onSample(SignalSample(Signals.DRIVING_RESTRICTED, SignalValue.Flag(on), CAR, clock.nowMs()))

        fun advance(ms: Long) = clock.advance(ms)
        fun decision(): DrivingDecision = monitor.recheck().decision
    }

    /** The strict behaviour, stated explicitly. (The default profile now states nothing: automatic.) */
    private val periodic = VehicleProfile("strict").withPeriodicGear()
    private val onChange = VehicleProfile("test car").withOnChangeGear()
    private val park = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)

    @Test
    fun anExplicitlyPeriodicCarLapsesAfterTheFreshnessWindowEvenWithALiveLink() {
        assertEquals(GearDeliverySetting.AUTOMATIC, VehicleProfile.DEFAULT.gearSetting)
        assertEquals(GearDeliverySetting.PERIODIC, periodic.gearSetting)
        val car = Car(periodic)
        car.connect()
        car.gear(GearPosition.PARK)
        assertEquals(park, car.decision())
        car.advance(2_000)
        car.monitor.onLinkAlive()
        assertEquals("a reading is fresh up to and including its limit", park, car.decision())
        car.advance(1)
        car.monitor.onLinkAlive()
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
    }

    @Test
    fun anOnChangeCarKeepsParkWhileTheLinkIsLiveAndItsSpeedKeepsArriving() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.monitor.onLinkAlive()
        repeat(30) {
            car.advance(1_000)
            car.monitor.onLinkAlive()
            car.speed(0.0)
            assertEquals("after ${it + 1} s", park, car.decision())
        }
    }

    @Test
    fun withoutLinkLivenessReportsAnOnChangeCarBehavesLikeAPeriodicOne() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(2_001)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
    }

    @Test
    fun linkSilenceBeyondTheWindowDropsToUnknown() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(1_500)
        car.monitor.onLinkAlive()
        car.advance(2_000)
        assertEquals(park, car.decision())
        car.advance(1)
        val d = car.decision()
        assertTrue(d.toString(), d is DrivingDecision.Unknown && d.restricted)
        car.monitor.onLinkAlive()
        assertEquals("traffic again, and the car never moved", park, car.decision())
    }

    @Test
    fun aKeepaliveFromTheFutureOrFromBeforeTheLinkCameUpProvesNothing() {
        val car = Car(onChange)
        car.monitor.onLinkAlive()
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(5_000)
        assertTrue(car.decision().restricted)
        car.monitor.onLinkAlive(observedAtMs = car.clock.nowMs() + 10_000)
        assertTrue("a keepalive dated in the future", car.decision().restricted)
    }

    @Test
    fun speedAboveZeroOverridesImmediatelyAndTheHoldResumesWhenItIsGone() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(5_000)
        car.monitor.onLinkAlive()
        assertEquals(park, car.decision())
        car.speed(8.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), car.monitor.decision.value)
        car.advance(500)
        car.monitor.onLinkAlive()
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), car.decision())
    }

    @Test
    fun theDrivingRestrictedFlagOverridesToo() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(5_000)
        car.monitor.onLinkAlive()
        car.restricted(true)
        assertEquals(DrivingDecision.Driving(DrivingReason.CAR_RESTRICTS), car.monitor.decision.value)
    }

    @Test
    fun aNewGearReadingReplacesTheHeldPark() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(5_000)
        car.monitor.onLinkAlive()
        car.gear(GearPosition.DRIVE)
        assertEquals(DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK), car.decision())
        car.advance(3_000)
        car.monitor.onLinkAlive()
        assertTrue("a stale Drive is not Park", car.decision().restricted)
    }

    @Test
    fun aNewerGearFromAnotherSourceEndsTheHoldEvenOnceItIsStale() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.advance(1_000)
        car.gear(GearPosition.DRIVE, PHONE)
        car.advance(3_000)
        car.monitor.onLinkAlive()
        assertTrue(car.decision().restricted)
    }

    @Test
    fun aLinkGapInvalidatesTheHoldEvenWhenTheSameSessionComesBack() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.monitor.onLinkAlive()
        car.advance(3_000)
        car.monitor.onLinkAlive()
        assertEquals(park, car.decision())

        car.monitor.onLink(LinkEvent.LinkDown("s1"))
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), car.decision())
        car.advance(500)
        car.connect("s1")
        car.monitor.onLinkAlive()
        assertTrue("the car must say its gear again", car.decision().restricted)

        car.gear(GearPosition.PARK)
        assertEquals(park, car.decision())
        car.advance(10_000)
        car.monitor.onLinkAlive()
        assertEquals(park, car.decision())
    }

    @Test
    fun aNewSessionDoesNotInheritAnything() {
        val car = Car(onChange)
        car.connect("s1")
        car.gear(GearPosition.PARK)
        car.advance(5_000)
        car.monitor.onLinkAlive()
        assertEquals(park, car.decision())

        car.connect("s2")
        car.monitor.onLinkAlive()
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        car.advance(1_000)
        car.monitor.onLinkAlive()
        assertTrue(car.decision().restricted)
        car.gear(GearPosition.PARK)
        assertEquals(park, car.decision())
    }

    @Test
    fun aReleasedSurfaceEndsEverything() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK)
        car.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        assertEquals(DrivingDecision.OffTrip, car.decision())
        car.monitor.onLinkAlive()
        car.connect("s1")
        car.advance(5_000)
        car.monitor.onLinkAlive()
        assertTrue("the old session's Park is gone", car.decision().restricted)
    }

    @Test
    fun anUntrustedParkIsNeverHeld() {
        val car = Car(onChange)
        car.connect()
        car.gear(GearPosition.PARK, PHONE)
        car.advance(5_000)
        car.monitor.onLinkAlive()
        assertTrue(car.decision().restricted)
    }

    @Test
    fun onlyTheGearCanBeDeclaredOnChange() {
        assertThrows(IllegalArgumentException::class.java) {
            VehicleProfile("bad", mapOf(Signals.SPEED to SignalDelivery.ON_CHANGE))
        }
        assertEquals(setOf(Signals.GEAR), onChange.onChangeSignals)
        assertEquals(SignalDelivery.PERIODIC, onChange.deliveryOf(Signals.SPEED))
    }
}
