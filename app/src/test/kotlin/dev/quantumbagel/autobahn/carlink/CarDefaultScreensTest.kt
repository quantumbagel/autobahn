// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.home.EditIntent
import org.junit.Assert.assertEquals
import org.junit.Test

class CarDefaultScreensTest {
    @Test
    fun aRememberedCarIsNamedFromItsKeyAndNeverGivenAnInventedName() {
        assertEquals(CarLabel.Named("acme roadster 2024"), CarDefaultScreens.label("acme/roadster/2024"))
        assertEquals(CarLabel.Named("acme roadster"), CarDefaultScreens.label("acme/roadster/unknown"))
        assertEquals(CarLabel.Named("acme fake unit"), CarDefaultScreens.label("partial:make=acme;hu-model=fake unit"))
        assertEquals(CarLabel.Named("acme"), CarDefaultScreens.label("car:make=acme"))
        assertEquals(CarLabel.UnnamedDisplay(1744, 720), CarDefaultScreens.label("picture:1744x720@240"))
        assertEquals(CarLabel.Unnamed, CarDefaultScreens.label("partial:"))
    }

    @Test
    fun theConnectedCarComesFirstEvenWithNothingRememberedAndAMissingChoiceIsNamed() {
        val remembered = mapOf(
            "b-car" to CarPreference(defaultScreen = "Gone"),
            "a-car" to CarPreference(lastScreen = "Trip", defaultScreen = "trip"),
        )
        val rows = CarDefaultScreens.rows(remembered, "new-car", "Fake Unit", listOf("Trip", "Night"))
        assertEquals(listOf("new-car", "a-car", "b-car"), rows.map { it.key })
        assertEquals(CarDefaultRow("new-car", "Fake Unit", connected = true, chosen = null, missing = null), rows[0])
        // Names compare like `:core`'s screen names (case-insensitively), and the stored spelling is the existing one.
        assertEquals("Trip", rows[1].chosen)
        assertEquals(null, rows[2].chosen)
        assertEquals("Gone", rows[2].missing)
        assertEquals(emptyList<CarDefaultRow>(), CarDefaultScreens.rows(emptyMap(), null, null, emptyList()))
    }

    @Test
    fun onlyAChosenDefaultSwitchesTheCarsLayoutAndRememberingWhatItShowsKeepsTheChoice() {
        val prefs = CarPreferences(InMemoryCarPreferenceStore())
        val doc = DefaultScreens.builtIn()
        prefs.remember("car", doc.copy(activeScreen = "Trip"))
        assertEquals("the car has its own layout", null, prefs.opensWith("car", doc, listOf("Trip", "Night")))

        prefs.setDefaultScreen("car", "Night")
        assertEquals(EditIntent.SwitchTo("Night"), prefs.opensWith("car", doc, listOf("Trip", "Night")))
        prefs.remember("car", doc.copy(activeScreen = "Trip"))
        assertEquals("Night", prefs.get("car")?.defaultScreen)
        // A default that was deleted since is skipped, not guessed.
        assertEquals(null, prefs.opensWith("car", doc, listOf("Trip")))

        prefs.setDefaultScreen("car", null)
        assertEquals(null, prefs.opensWith("car", doc, listOf("Trip", "Night")))
    }
}
