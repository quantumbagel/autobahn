// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.prefs.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetupRoutesTest {
    private val steps: List<Route.Setup> = listOf(
        Route.Choose,
        Route.CarSetup,
        Route.PickLayout(car = false),
        Route.PickLayout(car = true),
        Route.PickLayout(car = false, picked = LayoutChoice.Keep.key),
        Route.PickLayout(car = true, picked = StarterLayout.CUSTOM.id),
    )

    @Test
    fun everySetupStepSurvivesTheSavedState() {
        for (step in steps) assertEquals(step, SetupRouteKeys.restore(SetupRouteKeys.save(step)))
        // The keys the activity saved before setup had more steps still read the same.
        assertEquals(Route.Choose, SetupRouteKeys.restore("choose"))
        assertEquals(Route.CarSetup, SetupRouteKeys.restore("car"))
    }

    /** Older versions had a last step after the layout. An activity restored from there finds the same links and choice. */
    @Test
    fun theFormerLastStepOpensTheLayoutStep() {
        assertEquals(Route.PickLayout(car = false), SetupRouteKeys.restore("extras:device"))
        assertEquals(Route.PickLayout(car = true), SetupRouteKeys.restore("extras:car"))
        val blank = Route.PickLayout(car = true, picked = StarterLayout.CUSTOM.id)
        assertEquals("editing still opens", blank, SetupRouteKeys.restore("extras:car:edit"))
        assertEquals(
            Route.SetupPage(SettingsPage.ASSISTANT, blank), SetupRouteKeys.restore("setup-page:ASSISTANT:extras:car:edit"),
        )
    }

    @Test
    fun everyLayoutChoiceSurvivesTheSavedState() {
        for (key in StarterLayout.entries.map { it.id } + LayoutChoice.Keep.key) {
            val route = Route.PickLayout(car = false, picked = key)
            assertEquals(route, SetupRouteKeys.restore(SetupRouteKeys.save(route)))
        }
    }

    @Test
    fun aSettingsPageOpenedFromSetupKeepsItsStep() {
        for (page in SettingsPage.entries) for (step in steps) {
            val route = Route.SetupPage(page, step)
            assertEquals(route, SetupRouteKeys.restore(SetupRouteKeys.save(route)))
        }
    }

    @Test
    fun anythingUnreadableIsNoSetupRoute() {
        for (key in listOf(
            "", "home", "starting", "settings:", "layout", "layout:", "layout:boat", "layout:car:edit", "extras",
            "extras:car:x", "choose:car", "setup-page:", "setup-page:NOPE:choose", "setup-page:ABOUT:nope",
        )) {
            assertNull(key, SetupRouteKeys.restore(key))
        }
    }

    @Test
    fun theStepIndicatorCountsTwoOnThisDeviceAndThreeForACar() {
        assertNull(SetupProgress.of(Route.Choose))
        assertEquals(StepPosition(2, 2), SetupProgress.of(Route.PickLayout(car = false)))
        assertEquals(StepPosition(2, 3), SetupProgress.of(Route.CarSetup))
        assertEquals(StepPosition(3, 3), SetupProgress.of(Route.PickLayout(car = true)))
    }
}
