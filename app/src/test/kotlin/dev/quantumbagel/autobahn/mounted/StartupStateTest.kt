// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the closed "Open by itself" row says: never "On" for something Android does not do. */
class StartupStateTest {
    @Test
    fun aHomeAppAndroidHasNotTakenIsNotFinished() {
        for (way in OpenWay.entries) for (onPower in listOf(false, true)) {
            assertEquals(StartupState.UNFINISHED, StartupState.of(HomeAppState.OFFERED, onPower, way))
        }
    }

    @Test
    fun openingWithThePowerNeedsAWayToOpen() {
        assertEquals(StartupState.UNFINISHED, StartupState.of(HomeAppState.OFF, onPower = true, way = OpenWay.NONE))
        assertEquals(StartupState.ON, StartupState.of(HomeAppState.OFF, onPower = true, way = OpenWay.NOTIFICATION))
        assertEquals(StartupState.ON, StartupState.of(HomeAppState.HELD, onPower = true, way = OpenWay.BY_ITSELF))
    }

    @Test
    fun nothingTurnedOnIsOffAlsoWithoutNotifications() {
        for (way in OpenWay.entries) assertEquals(StartupState.OFF, StartupState.of(HomeAppState.OFF, onPower = false, way = way))
        assertEquals(StartupState.ON, StartupState.of(HomeAppState.HELD, onPower = false, way = OpenWay.BY_ITSELF))
    }
}
