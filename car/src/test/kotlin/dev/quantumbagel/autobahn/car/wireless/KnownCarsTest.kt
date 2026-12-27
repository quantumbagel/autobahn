// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class KnownCarsTest {
    private val stored = LinkedHashMap<String, String>()
    private var now = 1_000L
    private val store = object : KnownCars.Store {
        override fun read() = stored.toMap()
        override fun write(address: String, value: String?) {
            if (value == null) stored.remove(address) else stored[address] = value
        }
    }
    private val known = KnownCars(store) { now++ }
    private fun address(n: Int) = "02:00:00:00:00:%02X".format(n)

    @Test
    fun theLastUsedCarComesFirstAndSurvivesARestart() {
        known.remember(address(1), "Acme | Roadster\n2026")
        known.remember(address(2), "Van")
        known.remember(address(1), "Acme Roadster")
        assertEquals(listOf("Acme Roadster", "Van"), known.cars.value.map { it.name })
        val later = KnownCars(store)
        assertEquals("nothing is read until asked", emptyList<KnownCar>(), later.cars.value)
        later.load()
        assertEquals(known.cars.value, later.cars.value)
    }

    @Test
    fun aForgottenCarIsGoneFromStorage() {
        known.remember(address(1), "Van")
        known.forget(address(1))
        assertEquals(emptyMap<String, String>(), stored)
        assertEquals(emptyList<KnownCar>(), known.cars.value)
    }

    @Test
    fun oldCarsAndUnreadableEntriesDropOut() {
        stored[address(99)] = "not a time"
        for (i in 1..KnownCars.LIMIT + 3) known.remember(address(i), "Car $i")
        assertEquals((KnownCars.LIMIT + 3 downTo 4).map { "Car $it" }, known.cars.value.map { it.name })
        assertEquals(KnownCars.LIMIT + 1, stored.size) // the unreadable one is ignored, not counted
    }

    @Test
    fun namesAreCleanedAndNeverPrinted() {
        known.remember(address(1), " Van|\u0007 " + "x".repeat(200))
        val car = known.cars.value.single()
        assertEquals(64, car.name.length)
        assertFalse(car.name.any { it.isISOControl() })
        assertFalse(address(1) in car.toString() || "Van" in car.toString())
    }
}
