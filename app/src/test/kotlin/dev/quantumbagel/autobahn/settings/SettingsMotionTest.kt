// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import dev.quantumbagel.autobahn.prefs.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Which way a page arrives, and which pages keep their scroll position. */
class SettingsMotionTest {
    @Test
    fun aPageComesInForwardAndItsParentComesBack() {
        for (page in SettingsPage.entries) {
            assertEquals("$page opens", 1, settingsStep(page.parent, page))
            assertEquals("back from $page", -1, settingsStep(page, page.parent))
        }
    }

    @Test
    fun besideTheListEveryOtherDestinationIsAStepForwardAndTheSameOneIsNone() {
        for (from in SettingsPage.destinations) for (to in SettingsPage.destinations) {
            assertEquals("$from to $to", if (from == to) 0 else 1, settingsStep(from, to))
        }
        assertEquals(0, settingsStep(null, null))
    }

    @Test
    fun editingKeepsTheAppSearchAndBothParentScrollPositionsButLeavingDropsThem() {
        assertEquals(
            setOf(null, SettingsPage.APPS, SettingsPage.APP_PROFILES, SettingsPage.APP_PROFILE_EDITOR),
            settingsTrail(SettingsPage.APP_PROFILE_EDITOR),
        )
        assertFalse(SettingsPage.APP_PROFILE_EDITOR in settingsTrail(SettingsPage.APP_PROFILES))
        assertFalse(SettingsPage.APP_PROFILES in settingsTrail(SettingsPage.APPS))
    }

    @Test
    fun onlyTheWayBackIsKept() {
        assertEquals(setOf<SettingsPage?>(null), settingsTrail(null))
        assertEquals(setOf(null, SettingsPage.ABOUT), settingsTrail(SettingsPage.ABOUT))
        val trail = settingsTrail(SettingsPage.RAIL_POSITION)
        assertEquals(setOf(null, SettingsPage.DASHBOARD, SettingsPage.RAIL_POSITION), trail)
        assertFalse(SettingsPage.LAYOUTS in trail)
    }
}
