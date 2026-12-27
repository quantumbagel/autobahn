// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Night, fuel and the like stay what the car last said for the session; what Park is decided from always ages. */
class OnChangeReadingsTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val car = SignalSource.headUnit()

    private fun put(id: SignalId, value: SignalValue, source: SignalSource = car) {
        monitor.onSample(SignalSample(id, value, source, clock.nowMs()))
    }

    private fun reading(id: SignalId) = monitor.recheck().signals.reading(id)

    private fun connect(session: String = "s") = monitor.onLink(LinkEvent.LinkUp(session))

    @Test
    fun theCarsNightSettingOutlastsHoursOfSilence() {
        connect()
        put(Signals.NIGHT, SignalValue.Flag(true))
        put(Signals.FUEL_LEVEL, SignalValue.Numeric(40.0, SignalUnit.PERCENT))
        put(Signals.ODOMETER, SignalValue.Numeric(48_210.0, SignalUnit.KM))
        clock.advance(3 * 3_600_000)
        assertEquals(true, reading(Signals.NIGHT).flag)
        assertEquals(40.0, reading(Signals.FUEL_LEVEL).number)
        assertEquals(48_210.0, reading(Signals.ODOMETER).number)
        assertEquals("the age is still told", 3 * 3_600_000L, reading(Signals.NIGHT).ageMs)
        put(Signals.NIGHT, SignalValue.Flag(false))
        assertEquals(false, reading(Signals.NIGHT).flag)
    }

    @Test
    fun whatParkIsDecidedFromStillAgesInTwoSeconds() {
        connect()
        put(Signals.SPEED, SignalValue.Numeric(0.0, SignalUnit.KM_PER_H))
        put(Signals.GEAR, SignalValue.Gear(GearPosition.DRIVE))
        put(Signals.PARKING_BRAKE, SignalValue.Flag(true))
        put(Signals.DRIVING_RESTRICTED, SignalValue.Flag(false))
        clock.advance(2_001)
        for (id in listOf(Signals.SPEED, Signals.GEAR, Signals.PARKING_BRAKE, Signals.DRIVING_RESTRICTED)) {
            assertEquals("$id", Freshness.STALE, reading(id).freshness)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SignalDescriptor(SignalId("x"), "X", ValueKind.FLAG, freshnessMs = 2_000, safetyRelevant = true, onChange = true)
        }
    }

    @Test
    fun aLostSensorChannelEndsThem() {
        connect()
        put(Signals.NIGHT, SignalValue.Flag(true))
        monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        assertNull(reading(Signals.NIGHT).flag)
        assertEquals(SignalValue.Unknown(UnknownReason.MISSING), reading(Signals.NIGHT).value)
    }

    @Test
    fun aDroppedLinkLetsThemAgeAndTheSameSessionBringsThemBack() {
        connect()
        put(Signals.NIGHT, SignalValue.Flag(true))
        clock.advance(60_000)
        monitor.onLink(LinkEvent.LinkDown("s"))
        assertEquals(Freshness.STALE, reading(Signals.NIGHT).freshness)
        connect("s")
        assertEquals("the car says nothing new because nothing changed", true, reading(Signals.NIGHT).flag)
        connect("another trip")
        assertEquals(Freshness.MISSING, reading(Signals.NIGHT).freshness)
    }

    @Test
    fun onlyTheCarsOwnReadingIsKept() {
        connect()
        put(Signals.NIGHT, SignalValue.Flag(true), SignalSource("phone", trusted = false))
        clock.advance(30_001)
        assertEquals(Freshness.STALE, reading(Signals.NIGHT).freshness)
    }

    @Test
    fun keptReadingsSayNothingAboutPark() {
        connect()
        put(Signals.IGNITION, SignalValue.Flag(false))
        put(Signals.NIGHT, SignalValue.Flag(false))
        clock.advance(60_000)
        assertTrue(monitor.recheck().decision is DrivingDecision.Unknown)
    }
}
