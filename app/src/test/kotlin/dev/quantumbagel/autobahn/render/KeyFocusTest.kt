// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyFocusTest {
    private val log = mutableListOf<String>()
    private var comesBack = true
    private var homeThere = true
    private val landing = FocusLanding(
        leave = { log += "leave" },
        comeBack = { log += "back"; comesBack },
        home = { log += "home"; homeThere },
    )

    private fun surface(name: String, ready: Boolean = true) = FocusLanding.Surface { log += name; ready }

    @Test
    fun onTheBareDashboardTheFocusStartsAtHome() {
        assertTrue(landing.land())
        assertEquals(listOf("home"), log)
    }

    @Test
    fun aSurfaceTakesTheFocusAndGivesItBackToWhatWasLeft() {
        val apps = surface("apps")
        landing.open(apps)
        assertTrue(landing.land())
        landing.close(apps)
        assertTrue(landing.land())
        assertEquals(listOf("leave", "apps", "back"), log)
    }

    @Test
    fun whatWasLeftIsTriedOnceThenItIsHome() {
        comesBack = false
        val apps = surface("apps")
        landing.open(apps)
        landing.close(apps)
        assertTrue(landing.land())
        assertTrue(landing.land())
        assertEquals(listOf("leave", "back", "home", "home"), log)
    }

    @Test
    fun ofSeveralSurfacesTheNewestHasTheFocusAndTheDashboardIsLeftOnce() {
        val apps = surface("apps")
        val options = surface("options")
        landing.open(apps)
        landing.open(options)
        landing.land()
        landing.close(options)
        landing.land()
        assertEquals(listOf("leave", "options", "apps"), log)
    }

    @Test
    fun aSheetThatTakesAnothersPlaceKeepsTheFocusHoweverTheyAreSwapped() {
        val first = surface("first")
        val second = surface("second")
        landing.open(first)
        landing.close(first)
        landing.open(second)
        landing.land()
        assertEquals("second", log.last())
        assertTrue("the rail's Home never lights up in between", "home" !in log)
    }

    @Test
    fun aSurfaceThatIsStillLoadingIsAskedAgainInsteadOfFallingBackToHome() {
        landing.open(surface("empty list", ready = false))
        assertFalse(landing.land())
        assertFalse(landing.land())
        assertFalse("home" in log)
    }

    @Test
    fun aShortPressActsWhenItEndsAndAHoldWhileItIsDown() {
        val key = PressOrHold()
        assertEquals(1, key.down())
        assertNull("a held key repeats", key.down())
        assertTrue("released early: a press", key.up())
        assertFalse(key.up())

        assertEquals(2, key.down())
        assertTrue("long enough: a hold", key.held(2))
        assertFalse(key.held(2))
        assertFalse("its release is not a press as well", key.up())
        assertEquals("the next press starts afresh", 3, key.down())
    }

    @Test
    fun twoQuickPressesAreNeverTakenForOneHold() {
        val key = PressOrHold()
        val first = key.down()!!
        key.up()
        key.down()
        assertFalse("the first press's time ends during the second", key.held(first))
        assertTrue(key.up())
    }

    @Test
    fun aPressThatLosesItsFocusDoesNothing() {
        val key = PressOrHold()
        val press = key.down()!!
        key.cancel()
        assertFalse(key.held(press))
        assertFalse(key.up())
    }
}
