// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.link.message.SensorBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskReceiverTest {
    @Test
    fun onlyExplicitParkReleasesRestrictions() {
        val park = requireNotNull(deskSensors("park"))
        assertEquals(listOf(SensorBatch.GEAR_PARK), park.gear)
        assertEquals(listOf(true), park.parkingBrake)
        assertEquals(listOf(0), park.drivingStatus)
        assertEquals(listOf(0), park.speedE3)
        val stopped = requireNotNull(deskSensors("0"))
        assertEquals(listOf(SensorBatch.GEAR_DRIVE), stopped.gear)
        assertEquals(listOf(false), stopped.parkingBrake)
        assertEquals(listOf(31), stopped.drivingStatus)
        assertEquals(listOf(0), stopped.speedE3)
    }

    @Test
    fun usesKilometresPerHourAndRejectsInvalidReadings() {
        assertEquals(listOf(10_000), deskSensors("36")?.speedE3)
        assertEquals(listOf(44_444), deskSensors("160")?.speedE3)
        for (input in listOf(null, "", "unknown", "-1", "161", "drive")) assertNull(deskSensors(input))
    }
}
