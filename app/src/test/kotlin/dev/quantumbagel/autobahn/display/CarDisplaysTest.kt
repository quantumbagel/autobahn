// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.display

import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import org.junit.Assert.assertEquals
import org.junit.Test

class CarDisplaysTest {
    private class Memory(vararg entries: Pair<String, String>) : CarDisplayStore {
        val map = linkedMapOf(*entries)
        override fun all() = map.toMap()
        override fun put(car: String, display: String?) {
            if (display == null) map.remove(car) else map[car] = display
        }
    }

    private val picture = DisplayProfile("Car display", 1744, 720, 240)
    private val roadster = HeadUnitIdentity(make = "Acme", model = "Roadster", year = "2026")

    private fun connected(
        profile: DisplayProfile = picture, identity: HeadUnitIdentity? = roadster, name: String? = "Acme Roadster 2026",
        simulated: Boolean = false,
    ) = CarStatus(CarLinkPhase.CONNECTED, profile, simulated = simulated, carName = name, identity = identity)

    @Test
    fun aCarIsRememberedUnderItsNameAndSurvivesARestart() {
        val store = Memory()
        CarDisplays { store }.follow(connected())
        val again = CarDisplays { store }
        assertEquals(listOf(picture.copy(name = "Acme Roadster 2026")), again.all())
    }

    @Test
    fun aDriverOnTheRightIsRememberedAndOldLinesHaveNone() {
        val store = Memory("old" to "800x480@160 rv Van")
        CarDisplays { store }.follow(connected(picture.copy(driverOnRight = true)))
        val again = CarDisplays { store }.all().associateBy { it.name }
        assertEquals(picture.copy(name = "Acme Roadster 2026", driverOnRight = true), again["Acme Roadster 2026"])
        assertEquals("a name that starts like the mark", DisplayProfile("rv Van", 800, 480, 160), again["rv Van"])
    }

    @Test
    fun theLatestSizeOfACarReplacesTheOldOneAndOtherCarsStay() {
        val displays = CarDisplays { Memory() }
        displays.follow(connected())
        displays.follow(connected(picture.copy(widthPx = 1280)))
        displays.follow(connected(DisplayProfile("Car display", 800, 480, 160), identity = null, name = null))
        assertEquals(listOf(1280, 800), displays.all().map { it.widthPx })
    }

    @Test
    fun aSimulatedCarAndAConnectionWithoutAPictureAreNobodysDisplay() {
        val displays = CarDisplays { Memory() }
        displays.follow(connected(simulated = true))
        displays.follow(CarStatus(CarLinkPhase.CONNECTED))
        displays.follow(CarStatus(CarLinkPhase.LOST, picture, identity = roadster))
        assertEquals(emptyList<DisplayProfile>(), displays.all())
    }

    @Test
    fun aForgottenCarNoLongerCountsAndDamagedLinesAreSkipped() {
        val store = Memory("a" to "800x480@160 Van", "b" to "0x0@0 Broken", "c" to "nonsense")
        val displays = CarDisplays { store }
        assertEquals(listOf("Van"), displays.cars().map { it.display.name })
        displays.forget("a")
        assertEquals(emptyList<DisplayProfile>(), displays.all())
        assertEquals(setOf("b", "c"), store.map.keys)
    }
}
