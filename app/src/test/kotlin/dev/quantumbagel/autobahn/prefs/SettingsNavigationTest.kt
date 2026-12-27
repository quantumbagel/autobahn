// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings' destinations, their sub-pages and where Back goes from each, in one and in two columns. */
class SettingsNavigationTest {
    private val nav = Navigator(InMemoryAppPrefs(startChoice = StartChoice.THIS_DEVICE))

    @Test
    fun theListHasElevenDestinationsInThreeGroups() {
        assertEquals("Setup is the first thing in the list", listOf(SettingsPage.SETUP), SettingsSection.entries.first().pages)
        assertEquals(
            listOf(SettingsPage.APPEARANCE, SettingsPage.DASHBOARD, SettingsPage.APPS),
            SettingsSection.DASHBOARD.pages,
        )
        assertEquals(
            listOf(
                SettingsPage.CAR_SCREEN, SettingsPage.ASSISTANT, SettingsPage.NOTIFICATIONS, SettingsPage.AUTOMATIONS,
            ),
            SettingsSection.CAR.pages,
        )
        assertEquals(
            listOf(SettingsPage.PRIVACY, SettingsPage.BACKUP, SettingsPage.HEALTH, SettingsPage.ABOUT),
            SettingsSection.SYSTEM.pages,
        )
        // Every destination is in exactly one group, and the groups together are the list.
        assertEquals(SettingsPage.destinations, SettingsSection.entries.flatMap { it.pages })
        for (page in SettingsPage.entries) assertEquals(page.destination.section, page.section)
    }

    @Test
    fun onlyTheAppProfileEditorOpensFromASubPage() {
        assertEquals(SettingsPage.DASHBOARD, SettingsPage.LAYOUTS.parent)
        assertEquals(SettingsPage.DASHBOARD, SettingsPage.RAIL_POSITION.parent)
        assertEquals(SettingsPage.APPS, SettingsPage.APP_WINDOWS.parent)
        assertEquals(SettingsPage.APPS, SettingsPage.APP_PROFILES.parent)
        assertEquals(SettingsPage.APP_PROFILES, SettingsPage.APP_PROFILE_EDITOR.parent)
        assertEquals(SettingsPage.APPS, SettingsPage.APP_PROFILE_EDITOR.destination)
        assertEquals(SettingsPage.HEALTH, SettingsPage.PREVIEW.parent)
        assertEquals(SettingsPage.HEALTH, SettingsPage.DEVELOPER.parent)
        // The car page is opened directly from Home and from first launch: it is a destination of its own.
        assertNull(SettingsPage.CAR_SCREEN.parent)
        assertNull(SettingsPage.BACKUP.parent)
        assertNull(SettingsPage.NOTIFICATIONS.parent)
        for (page in SettingsPage.entries) {
            val parent = page.parent ?: continue
            if (page == SettingsPage.APP_PROFILE_EDITOR) continue
            assertNull("$page opens from a sub-page", parent.parent)
            assertTrue(parent in SettingsPage.destinations)
            assertEquals(parent, page.destination)
        }
    }

    @Test
    fun backFromAnAppReturnsToProfilesThenAppsInEitherLayout() {
        val editor = Route.Settings(SettingsPage.APP_PROFILE_EDITOR)
        val profiles = Route.Settings(SettingsPage.APP_PROFILES)
        for (wide in listOf(false, true)) {
            assertEquals(profiles, nav.back(editor, twoPane = wide))
            assertEquals(Route.Settings(SettingsPage.APPS), nav.back(profiles, twoPane = wide))
        }
    }

    @Test
    fun profilesDoNotSkipAppsWhenSettingsWereOpenedFromSetup() {
        val first = Navigator(InMemoryAppPrefs())
        val editor = first.open(SettingsPage.APP_PROFILE_EDITOR, Route.CarSetup)
        val profiles = first.open(SettingsPage.APP_PROFILES, Route.CarSetup)
        val apps = first.open(SettingsPage.APPS, Route.CarSetup)
        assertEquals(profiles, first.back(editor))
        assertEquals(apps, first.back(profiles))
        assertEquals(Route.CarSetup, first.back(apps))
        assertEquals(Route.Settings(SettingsPage.APPS), first.back(Route.Settings(SettingsPage.APP_PROFILES)))
        assertEquals(Route.Choose, first.back(Route.Settings(SettingsPage.APPS)))
    }

    @Test
    fun inOneColumnBackStepsOutOneLevelAtATime() {
        assertEquals(Route.Settings(SettingsPage.APPS), nav.back(Route.Settings(SettingsPage.APP_WINDOWS)))
        assertEquals(Route.Settings(), nav.back(Route.Settings(SettingsPage.APPS)))
        assertEquals(Route.Settings(SettingsPage.DASHBOARD), nav.back(Route.Settings(SettingsPage.RAIL_POSITION)))
        assertEquals(Route.Settings(SettingsPage.DASHBOARD), nav.back(Route.Settings(SettingsPage.LAYOUTS)))
        assertEquals(Route.Settings(), nav.back(Route.Settings(SettingsPage.BACKUP)))
        assertEquals(Route.Settings(), nav.back(Route.Settings(SettingsPage.CAR_SCREEN)))
        assertEquals(Route.Home, nav.back(Route.Settings()))
    }

    @Test
    fun inTwoColumnsATopLevelPageIsTheListLevelSoBackLeaves() {
        assertEquals(Route.Home, nav.back(Route.Settings(SettingsPage.CAR_SCREEN), twoPane = true))
        assertEquals(Route.Home, nav.back(Route.Settings(SettingsPage.APPEARANCE), twoPane = true))
        assertEquals(Route.Home, nav.back(Route.Settings(), twoPane = true))
        // A sub-page still goes back to its page, in the right column.
        assertEquals(
            Route.Settings(SettingsPage.APPS),
            nav.back(Route.Settings(SettingsPage.APP_WINDOWS), twoPane = true),
        )
        assertEquals(
            Route.Settings(SettingsPage.DASHBOARD),
            nav.back(Route.Settings(SettingsPage.RAIL_POSITION), twoPane = true),
        )
    }

    @Test
    fun theFirstStepsCanBeRunAgainAndBackReturnsToSetup() {
        assertEquals(Route.Settings(SettingsPage.SETUP), nav.back(Route.Choose, again = true))
        assertNull("on the first launch there is nothing behind it", nav.back(Route.Choose))
    }

    @Test
    fun openedFromTheFirstLaunchQuestionBackReturnsToIt() {
        val first = Navigator(InMemoryAppPrefs())
        assertEquals(Route.Choose, first.back(Route.Settings(SettingsPage.APP_WINDOWS)))
        assertEquals(Route.Choose, first.back(Route.Settings(SettingsPage.CAR_SCREEN), twoPane = true))
    }

    @Test
    fun aSavedNameThisBuildDoesNotKnowOpensTheList() {
        assertEquals(SettingsPage.APP_WINDOWS, SettingsPage.fromSavedName("APP_WINDOWS"))
        assertEquals(SettingsPage.CAR_SCREEN, SettingsPage.fromSavedName("CAR_SCREEN"))
        assertEquals(SettingsPage.BACKUP, SettingsPage.fromSavedName("BACKUP"))
        // Names from before the reorganisation, and nonsense.
        assertNull(SettingsPage.fromSavedName("DISPLAY"))
        assertNull(SettingsPage.fromSavedName("PROFILES"))
        assertNull(SettingsPage.fromSavedName(""))
    }
}
