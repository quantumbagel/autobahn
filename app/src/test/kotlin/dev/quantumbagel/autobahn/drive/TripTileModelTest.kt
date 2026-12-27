// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class TripTileModelTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val car = SignalSource("head unit", trusted = true, simulated = false)
    private val sessions = SessionClock()

    private fun frame() =
        monitor.recheck().let { VehicleFrame(it, simulated = false, sessionSinceMs = sessions.observe(it)) }

    @Test
    fun withNoCarEverythingIsUnknownAndNoTimeIsCounted() {
        val m = TripTileModel.from(frame(), Units(UnitSystem.METRIC, Locale.US))
        assertEquals(CarConnection.NONE, m.connection)
        assertEquals(ShownValue.Unknown(UnknownReason.MISSING), m.distance.value)
        assertEquals(ShownValue.Unknown(UnknownReason.MISSING), m.odometer.value)
        assertNull(m.elapsedMs)
    }

    @Test
    fun distanceHasSourceAndAgeGoesUnknownWhenTheLinkDropsAndTimeCountsFromLinkUp() {
        monitor.onLink(LinkEvent.LinkUp("s1"))
        frame()
        clock.advance(65 * 60_000L)
        monitor.onSample(
            SignalSample(
                Signals.TRIP_DISTANCE,
                SignalValue.Numeric(42.25, SignalUnit.KM),
                car,
                clock.nowMs() - 500
            )
        )
        var m = TripTileModel.from(frame(), Units(UnitSystem.METRIC, Locale.US))
        assertEquals(ShownValue.Number("42.3", "km"), m.distance.value)
        assertEquals("head unit", m.distance.provider)
        assertEquals(500L, m.distance.ageMs)
        assertEquals(65 * 60_000L, m.elapsedMs)
        assertEquals(1L to 5L, TripTileModel.hoursMinutes(m.elapsedMs!!))

        // The car sends it only when it changes: unchanged while the car is connected, its age still told.
        clock.advance(20_000)
        m = TripTileModel.from(frame(), Units(UnitSystem.METRIC, Locale.US))
        assertEquals(ShownValue.Number("42.3", "km"), m.distance.value)
        assertEquals(20_500L, m.distance.ageMs)

        // A lost link of the same session keeps counting; a new session starts again; no car clears it.
        monitor.onLink(LinkEvent.LinkDown("s1"))
        m = TripTileModel.from(frame())
        assertEquals("nobody says it is unchanged now: never the old number", ShownValue.Unknown(UnknownReason.STALE), m.distance.value)
        assertEquals(CarConnection.LOST, m.connection)
        assertEquals(65 * 60_000L + 20_000L, TripTileModel.from(frame()).elapsedMs)
        monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        assertNull(TripTileModel.from(frame()).elapsedMs)
        monitor.onLink(LinkEvent.LinkUp("s2"))
        assertEquals(0L, TripTileModel.from(frame()).elapsedMs)
    }

    @Test
    fun theTripIsInThePersonsUnits() {
        monitor.onLink(LinkEvent.LinkUp("s1"))
        val at = clock.nowMs()
        monitor.onSample(SignalSample(Signals.TRIP_DISTANCE, SignalValue.Numeric(42.25, SignalUnit.KM), car, at))
        monitor.onSample(SignalSample(Signals.ODOMETER, SignalValue.Numeric(123_456.0, SignalUnit.KM), car, at))
        val us = TripTileModel.from(frame(), Units(UnitSystem.US, Locale.US))
        assertEquals(ShownValue.Number("26.3", "mi"), us.distance.value)
        assertEquals(ShownValue.Number("76,712", "mi"), us.odometer.value)
        val german = TripTileModel.from(frame(), Units(UnitSystem.METRIC, Locale.GERMANY))
        assertEquals(ShownValue.Number("123.456", "km"), german.odometer.value)
    }
}
