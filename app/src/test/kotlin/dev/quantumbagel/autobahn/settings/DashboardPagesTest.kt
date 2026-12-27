// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.display.ChromeSettings
import dev.quantumbagel.autobahn.display.KnownCarDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardPagesTest {
    private val roadster = KnownCarDisplay("acme/roadster/2024", DisplayProfiles.WIDE_CAR)
    private val van = KnownCarDisplay("acme/van/2020", DisplayProfiles.COMPACT)
    private val cars = listOf(roadster, van)

    @Test
    fun onlyTheCarAskedAboutIsRemoved() {
        assertNull(removableCar(cars, asked = null, connected = null))
        assertEquals(van, removableCar(cars, asked = van.key, connected = null))
        assertEquals(van, removableCar(cars, asked = van.key, connected = roadster.key))
        assertNull(removableCar(listOf(roadster), asked = van.key, connected = null))
    }

    @Test
    fun aCarThatConnectsWhileItIsAskedAboutIsKept() {
        assertNull(removableCar(cars, asked = van.key, connected = van.key))
    }

    @Test
    fun theClosedRowSaysWhatHappensToTheBars() {
        fun label(status: Boolean, navigation: Boolean) =
            barsLabel(ChromeSettings(hideStatus = status, hideNavigation = navigation))
        assertEquals(R.string.display_bars_hidden, label(status = true, navigation = true))
        assertEquals(R.string.display_bars_one_hidden, label(status = true, navigation = false))
        assertEquals(R.string.display_bars_one_hidden, label(status = false, navigation = true))
        assertEquals(R.string.display_bars_shown, label(status = false, navigation = false))
    }
}
