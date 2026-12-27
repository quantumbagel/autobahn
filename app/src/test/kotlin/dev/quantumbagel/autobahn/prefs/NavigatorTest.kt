// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigatorTest {
    @Test
    fun firstLaunchAsksOnceAndRemembersTheAnswer() {
        val prefs = InMemoryAppPrefs()
        assertEquals(Route.Choose, Navigator(prefs).start())
        assertEquals(Route.PickLayout(car = false), Navigator(prefs).choose(StartChoice.THIS_DEVICE))
        assertEquals(StartChoice.THIS_DEVICE, prefs.startChoice)
        // The next launch (a new navigator over the same preferences) goes straight to Home.
        assertEquals(Route.Home, Navigator(prefs).start())
    }

    @Test
    fun thisDeviceIsWhereLayoutHome() {
        val nav = Navigator(InMemoryAppPrefs())
        val layout = nav.choose(StartChoice.THIS_DEVICE)
        assertEquals(Route.PickLayout(car = false), layout)
        assertEquals(Route.Home, nav.next(layout as Route.Setup))
    }

    @Test
    fun carDisplayIsWhereCarLayoutHome() {
        val prefs = InMemoryAppPrefs()
        val nav = Navigator(prefs)
        assertEquals(Route.CarSetup, nav.choose(StartChoice.CAR_SCREEN))
        // Stored at once, so the car connection behaves as before whatever happens next.
        assertEquals(StartChoice.CAR_SCREEN, prefs.startChoice)
        assertEquals(Route.PickLayout(car = true), nav.next(Route.CarSetup))
        assertEquals(Route.Home, nav.next(Route.PickLayout(car = true)))
        assertEquals(Route.Home, Navigator(prefs).start())
    }

    @Test
    fun skippingTheCertificateKeepsTheCarChoiceAndStillReachesHome() {
        val prefs = InMemoryAppPrefs()
        val nav = Navigator(prefs)
        val car = nav.choose(StartChoice.CAR_SCREEN) as Route.Setup
        // "Skip for now" is the same step forward: nothing waits for a certificate.
        val layout = nav.next(car) as Route.Setup
        assertEquals(Route.Home, nav.next(layout))
        assertEquals(StartChoice.CAR_SCREEN, prefs.startChoice)
    }

    @Test
    fun theFirstQuestionNeedsAnAnswerToMoveOn() {
        val prefs = InMemoryAppPrefs()
        assertEquals(Route.Choose, Navigator(prefs).next(Route.Choose))
        assertNull(prefs.startChoice)
    }

    @Test
    fun backGoesOneStepBackAndLeavesTheAppFromTheFirstQuestion() {
        val nav = Navigator(InMemoryAppPrefs())
        assertNull(nav.back(Route.Choose))
        assertEquals(Route.Choose, nav.back(Route.CarSetup))
        assertEquals(Route.Choose, nav.back(Route.PickLayout(car = false)))
        assertEquals(Route.CarSetup, nav.back(Route.PickLayout(car = true)))
        assertEquals("whatever was tapped", Route.CarSetup, nav.back(Route.PickLayout(car = true, picked = "custom")))
    }

    @Test
    fun backFromEveryStepWorksTheSameOnceTheChoiceIsStored() {
        // The choice is stored at step 1; going back must not depend on what is stored.
        for (stored in listOf(null, StartChoice.THIS_DEVICE, StartChoice.CAR_SCREEN)) {
            val nav = Navigator(InMemoryAppPrefs(stored))
            assertEquals("$stored", Route.Choose, nav.back(Route.CarSetup))
            assertEquals("$stored", Route.CarSetup, nav.back(Route.PickLayout(car = true)))
            assertEquals("$stored", Route.Choose, nav.back(Route.PickLayout(car = false)))
        }
    }

    @Test
    fun choosingAgainAfterGoingBackReplacesTheAnswer() {
        val prefs = InMemoryAppPrefs()
        val nav = Navigator(prefs)
        nav.choose(StartChoice.CAR_SCREEN)
        assertEquals(Route.Choose, nav.back(Route.CarSetup))
        assertEquals(Route.PickLayout(car = false), nav.choose(StartChoice.THIS_DEVICE))
        assertEquals(StartChoice.THIS_DEVICE, prefs.startChoice)
    }

    @Test
    fun aSettingsPageOpenedFromSetupReturnsToItsStep() {
        val nav = Navigator(InMemoryAppPrefs(StartChoice.CAR_SCREEN))
        val car = nav.open(SettingsPage.CAR_SCREEN, Route.CarSetup)
        assertEquals(Route.SetupPage(SettingsPage.CAR_SCREEN, Route.CarSetup), car)
        assertEquals(Route.CarSetup, nav.back(car))

        // The choice that was tapped but not applied yet is still there.
        val layout = Route.PickLayout(car = true, picked = "custom")
        for (page in listOf(SettingsPage.ASSISTANT, SettingsPage.SETUP, SettingsPage.APP_WINDOWS)) {
            assertEquals(layout, nav.back(nav.open(page, layout)))
        }
        // A page the Car page opens from setup still returns to the step, not to the settings list.
        assertEquals(Route.CarSetup, nav.back(nav.open(SettingsPage.APP_WINDOWS, Route.CarSetup)))
    }

    @Test
    fun alreadyChosenGoesToHome() {
        for (stored in StartChoice.entries) {
            assertEquals(Route.Home, Navigator(InMemoryAppPrefs(stored)).start())
        }
    }

    @Test
    fun knownChoiceNeverReadsTheDiskBeforeThePreload() {
        var reads = 0
        val prefs = PreloadedAppPrefs {
            object : AppPrefs by InMemoryAppPrefs() {
                override var startChoice: StartChoice?
                    get() = StartChoice.CAR_SCREEN.also { reads++ }
                    set(_) {}
            }
        }
        val nav = Navigator(prefs)
        assertNull(nav.knownChoice())
        assertEquals(0, reads)
        prefs.preload()
        assertEquals(StartChoice.CAR_SCREEN, nav.knownChoice())
        assertEquals(1, reads)
    }

    @Test
    fun theChoiceCanBeChangedLaterAndSettingsAreShallow() {
        val prefs = InMemoryAppPrefs(startChoice = StartChoice.CAR_SCREEN)
        prefs.startChoice = StartChoice.THIS_DEVICE
        val nav = Navigator(prefs)
        assertEquals(Route.Home, nav.start())
        // A sub-page goes back to the page it opens from, that page to the list, the list to Home.
        assertEquals(Route.Settings(SettingsPage.HEALTH), nav.back(Route.Settings(SettingsPage.PREVIEW)))
        assertEquals(Route.Settings(), nav.back(Route.Settings(SettingsPage.HEALTH)))
        assertEquals(Route.Home, nav.back(Route.Settings()))
        assertNull(nav.back(Route.Home))
        assertNull(nav.back(Route.Choose))
        assertNull(nav.back(Route.Starting))
    }
}
