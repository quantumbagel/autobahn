// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.drive.CarOffer
import dev.quantumbagel.autobahn.drive.ShownValue
import dev.quantumbagel.autobahn.drive.TripTileModel
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.drive.VehicleTileModel
import dev.quantumbagel.autobahn.link.message.EnvironmentReading
import dev.quantumbagel.autobahn.link.message.FuelReading
import dev.quantumbagel.autobahn.link.message.OdometerReading
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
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

/** Fuel, odometer and outside temperature: only plausible values, and a reason in place of one that isn't coming. */
class CarDataReadingsTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val link = CarVehicleLink({ monitor }, "car", clock).also { it.up() }

    private fun send(batch: SensorBatch) = link.onBatch(batch, clock.nowMs())

    private fun value(id: dev.quantumbagel.autobahn.vehicle.signals.SignalId) = monitor.view().signals.reading(id).value

    private val invalid = SignalValue.Unknown(UnknownReason.INVALID)

    @Test
    fun plausibleReadingsBecomeSignals() {
        send(
            SensorBatch(
                fuel = listOf(FuelReading(level = 40, range = 312, low = false)),
                odometer = listOf(OdometerReading(totalKmE1 = 482_104, tripKmE1 = 125)),
                environment = listOf(EnvironmentReading(-7_500)),
            ),
        )
        assertEquals(SignalValue.Numeric(40.0, SignalUnit.PERCENT), value(Signals.FUEL_LEVEL))
        assertEquals(SignalValue.Flag(false), value(Signals.FUEL_LOW))
        assertEquals(SignalValue.Numeric(48_210.4, SignalUnit.KM), value(Signals.ODOMETER))
        assertEquals(SignalValue.Numeric(12.5, SignalUnit.KM), value(Signals.TRIP_DISTANCE))
        assertEquals(SignalValue.Numeric(-7.5, SignalUnit.CELSIUS), value(Signals.OUTSIDE_TEMP))
        assertTrue("its unit is unknown", value(Signals.FUEL_RANGE) is SignalValue.Unknown)
    }

    @Test
    fun implausibleReadingsAreNeverNumbers() {
        for (level in listOf(-1, 101, 255, Int.MAX_VALUE)) {
            send(SensorBatch(fuel = listOf(FuelReading(level = level))))
            assertEquals("$level", invalid, value(Signals.FUEL_LEVEL))
        }
        for (total in listOf(0, -5, 20_000_001, Int.MIN_VALUE)) {
            send(SensorBatch(odometer = listOf(OdometerReading(totalKmE1 = total))))
            assertEquals("$total", invalid, value(Signals.ODOMETER))
        }
        send(SensorBatch(odometer = listOf(OdometerReading(totalKmE1 = 1_000, tripKmE1 = 1_001))))
        assertEquals("a trip longer than the car's life", invalid, value(Signals.TRIP_DISTANCE))
        // 21 would be whole degrees and 215 tenths in a car with another scale: not 0.02 or 0.2 °C.
        for (t in listOf(21, 215, -40, 600, 60_001, Int.MIN_VALUE)) {
            send(SensorBatch(environment = listOf(EnvironmentReading(t))))
            assertEquals("$t", invalid, value(Signals.OUTSIDE_TEMP))
        }
        send(SensorBatch(environment = listOf(EnvironmentReading(0))))
        assertEquals(SignalValue.Numeric(0.0, SignalUnit.CELSIUS), value(Signals.OUTSIDE_TEMP))
    }

    @Test
    fun aFieldTheCarLeftOutSaysNothing() {
        send(SensorBatch(fuel = listOf(FuelReading()), odometer = listOf(OdometerReading()), environment = listOf(EnvironmentReading())))
        for (id in listOf(Signals.FUEL_LEVEL, Signals.FUEL_LOW, Signals.ODOMETER, Signals.OUTSIDE_TEMP)) {
            assertEquals("$id", SignalValue.Unknown(UnknownReason.MISSING), value(id))
        }
    }

    @Test
    fun aCarWithoutThemSaysSoAndParkIsUntouched() {
        link.onSensorEvent(SensorChannelEvent.Started(SensorType.SPEED, clock.nowMs()))
        link.onSensorEvent(SensorChannelEvent.Started(SensorType.GEAR, clock.nowMs()))
        send(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)))
        val before = monitor.recheck()
        for ((type, reason) in listOf(
            SensorType.FUEL to SensorUnavailableReason.NOT_OFFERED,
            SensorType.ODOMETER to SensorUnavailableReason.START_REJECTED,
            SensorType.ENVIRONMENT to SensorUnavailableReason.ERROR_REPORTED,
        )) link.onSensorEvent(SensorChannelEvent.Unavailable(type, reason, atMs = clock.nowMs()))
        val after = monitor.recheck()
        assertEquals(before.decision, after.decision)
        assertEquals(before.gear, after.gear)
        assertNull(link.sensorLoss)
        assertEquals(SignalValue.Unknown(UnknownReason.NOT_REPORTED), value(Signals.FUEL_LEVEL))
        assertEquals(SignalValue.Unknown(UnknownReason.NOT_REPORTED), value(Signals.TRIP_DISTANCE))
        assertEquals(SignalValue.Unknown(UnknownReason.DISCONNECTED), value(Signals.OUTSIDE_TEMP))
        val trip = TripTileModel.from(VehicleFrame(after, simulated = false, sessionSinceMs = null))
        assertEquals(ShownValue.Unknown(UnknownReason.NOT_REPORTED), trip.odometer.value)
    }

    @Test
    fun theNightSettingLastsUntilTheCarSaysOtherwiseOrStopsProvidingIt() {
        send(SensorBatch(nightMode = listOf(true)))
        clock.advance(20 * 60_000)
        assertEquals(SignalValue.Flag(true), value(Signals.NIGHT))
        link.onSensorEvent(
            SensorChannelEvent.Unavailable(SensorType.NIGHT_MODE, SensorUnavailableReason.ERROR_REPORTED, atMs = clock.nowMs()),
        )
        assertEquals(SignalValue.Unknown(UnknownReason.DISCONNECTED), value(Signals.NIGHT))
    }

    @Test
    fun theVehicleTileAddsFuelAndTemperatureOnlyWhenTheCarSendsThem() {
        assertEquals(listOf(Signals.GEAR), VehicleTileModel.from(monitor.view(), false).secondary.map { it.id })
        send(SensorBatch(fuel = listOf(FuelReading(level = 8, low = true)), environment = listOf(EnvironmentReading(3_000))))
        val tile = VehicleTileModel.from(monitor.view(), false)
        assertEquals(listOf(Signals.GEAR, Signals.FUEL_LEVEL, Signals.OUTSIDE_TEMP), tile.secondary.map { it.id })
        assertTrue(tile.lowFuel)
        // Shown large, it is not repeated below.
        val large = VehicleTileModel.from(monitor.view(), false, primary = Signals.FUEL_LEVEL)
        assertEquals(listOf(Signals.GEAR, Signals.OUTSIDE_TEMP), large.secondary.map { it.id })
    }

    @Test
    fun aLowFuelWarningWithoutALevelHasItsOwnLine() {
        send(SensorBatch(fuel = listOf(FuelReading(low = true))))
        val tile = VehicleTileModel.from(monitor.view(), false)
        assertEquals(listOf(Signals.GEAR, Signals.FUEL_LOW), tile.secondary.map { it.id })
    }

    @Test
    fun theDetailsSayWhatThisCarOffers() {
        val offers = CarOffer.of(
            mapOf(
                SensorType.SPEED to SensorChannelEvent.Started(SensorType.SPEED),
                SensorType.FUEL to SensorChannelEvent.Unavailable(SensorType.FUEL, SensorUnavailableReason.NOT_OFFERED),
                SensorType.GEAR to SensorChannelEvent.Unavailable(SensorType.GEAR, SensorUnavailableReason.CHANNEL_CLOSED),
            ),
        ).associateBy { it.label }
        assertEquals(SensorType.REQUEST_ORDER.size, offers.size)
        assertEquals(R.string.car_offer_yes, offers.getValue(R.string.signal_speed).state)
        assertEquals(R.string.car_offer_no, offers.getValue(R.string.signal_fuel_level).state)
        assertEquals(R.string.car_offer_stopped, offers.getValue(R.string.signal_gear).state)
        assertEquals(R.string.car_offer_asking, offers.getValue(R.string.trip_odometer).state)
        assertFalse(offers.getValue(R.string.signal_gear).available)
    }
}
