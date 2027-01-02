// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class, TestingOnly::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.SensorTimeline
import dev.quantumbagel.autobahn.headunit.SimIdentity
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.SessionConfig
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The simulated car's bytes, through the real session and the app's own mapping, to what is said of its readings. */
class SimulatedCarDataTest {
    @Test
    fun fuelOdometerAndTemperatureReachTheMonitor() = runTest {
        val now = MonotonicClock { testScheduler.currentTime }
        val clock = VehicleClock { testScheduler.currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock, gearDelivery = inMemoryGearDelivery())
        val car = CarVehicleLink({ monitor }, "sim", clock, CarSignals.SIMULATED_SOURCE)
        val wire = MemoryLink.pair()
        val profile = HeadUnitProfile.WIDE
        val sim = SimulatedHeadUnit(wire.headUnit, profile, clock = now, identity = SimIdentity.create())
        val made = ThrowawayIdentity.generate(commonName = "Autobahn throwaway phone (tests)")
        val phone = (IdentityImporter().fromPem(made.certificatePem(), made.privateKeyPem()) as IdentityResult.Ok).identity
        val session = CarSession(
            wire.phone, phone, SessionConfig(touchConvention = profile.touchConvention), now, LinkTimeline(now), 1,
        )
        car.up()
        backgroundScope.launch {
            session.events.collect { e ->
                when (e) {
                    is CarEvent.Sensors -> car.onBatch(e.batch, e.receivedAtMs)
                    is CarEvent.SensorChannel -> car.onSensorEvent(e.event)
                    else -> Unit
                }
            }
        }
        sim.start(backgroundScope)
        session.start(backgroundScope)
        withTimeout(30_000) { sim.awaitRecord { SensorType.ENVIRONMENT in it.sensorRequests } }
        sim.replay(SensorTimeline.SHORT_DRIVE)
        advanceTimeBy(100)
        runCurrent()

        val view = monitor.recheck()
        fun shown(id: SignalId, units: Units): String {
            val value = view.signals.reading(id).value as SignalValue.Numeric
            return "${units.number(value.amount, value.unit)} ${value.unit?.let(units::symbol)}"
        }
        val metric = UnitChoice.METRIC.units(Locale.US)
        assertEquals("48,211 km", shown(Signals.ODOMETER, metric))
        assertEquals("0.1 km", shown(Signals.TRIP_DISTANCE, metric))
        assertEquals("62 %", shown(Signals.FUEL_LEVEL, metric))
        assertEquals("7.5 °C", shown(Signals.OUTSIDE_TEMP, metric))
        assertEquals("in the person's units", "46 °F", shown(Signals.OUTSIDE_TEMP, UnitChoice.US.units(Locale.US)))
        assertEquals("11 % cooked", shown(Signals.OUTSIDE_TEMP, UnitChoice.FREEDOM.units(Locale.US)))
        session.stop()
    }
}
