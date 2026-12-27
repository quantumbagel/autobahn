// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.EnvironmentReading
import dev.quantumbagel.autobahn.link.message.FuelReading
import dev.quantumbagel.autobahn.link.message.OdometerReading
import dev.quantumbagel.autobahn.link.message.SensorBatch
import kotlin.math.roundToInt

/**
 * A scripted drive: sensor batches at offsets in milliseconds. Other modules replay these through the real link with
 * [SimulatedHeadUnit.replay]. Values are synthetic.
 */
data class SensorTimeline(val entries: List<Entry>) {
    data class Entry(val atMillis: Long, val batch: SensorBatch)

    init {
        require(entries.zipWithNext().all { (a, b) -> a.atMillis <= b.atMillis }) { "entries must be in time order" }
    }

    class Builder {
        private val entries = ArrayList<Entry>()

        fun at(
            millis: Long,
            speedKmh: Double? = null,
            gear: Int? = null,
            parkingBrake: Boolean? = null,
            drivingRestricted: Boolean? = null,
            night: Boolean? = null,
            fuelPercent: Int? = null,
            lowFuel: Boolean? = null,
            odometerKm: Double? = null,
            tripKm: Double? = null,
            outsideCelsius: Double? = null,
        ): Builder = apply {
            entries += Entry(
                millis,
                SensorBatch(
                    speedE3 = listOfNotNull(speedKmh?.let { (it / 3.6 * 1000).roundToInt() }),
                    gear = listOfNotNull(gear),
                    parkingBrake = listOfNotNull(parkingBrake),
                    nightMode = listOfNotNull(night),
                    drivingStatus = listOfNotNull(drivingRestricted?.let { if (it) 31 else 0 }),
                    fuel = if (fuelPercent == null && lowFuel == null) emptyList()
                    else listOf(FuelReading(level = fuelPercent, low = lowFuel)),
                    odometer = if (odometerKm == null && tripKm == null) emptyList()
                    else listOf(OdometerReading(odometerKm?.let(::tenths), tripKm?.let(::tenths))),
                    environment = listOfNotNull(outsideCelsius).map { EnvironmentReading((it * 1000).roundToInt()) },
                ),
            )
        }

        private fun tenths(km: Double): Int = (km * 10).roundToInt()

        fun build(): SensorTimeline = SensorTimeline(entries.sortedBy { it.atMillis })
    }

    companion object {
        fun build(block: Builder.() -> Unit): SensorTimeline = Builder().apply(block).build()

        /** Park → drive to 50 km/h → stop at a light → park again, with the brake and night mode changing. */
        val SHORT_DRIVE: SensorTimeline = build {
            at(
                0,
                speedKmh = 0.0,
                gear = SensorBatch.GEAR_PARK,
                parkingBrake = true,
                drivingRestricted = false,
                night = false,
                fuelPercent = 62,
                lowFuel = false,
                odometerKm = 48_210.4,
                tripKm = 0.0,
                outsideCelsius = 7.5,
            )
            at(1_000, gear = SensorBatch.GEAR_DRIVE, parkingBrake = false, drivingRestricted = true)
            at(2_000, speedKmh = 30.0)
            at(3_000, speedKmh = 50.0, night = true)
            at(4_000, speedKmh = 0.0, odometerKm = 48_210.5, tripKm = 0.1)
            at(5_000, speedKmh = 0.0, gear = SensorBatch.GEAR_PARK, parkingBrake = true, drivingRestricted = false)
        }
    }
}
