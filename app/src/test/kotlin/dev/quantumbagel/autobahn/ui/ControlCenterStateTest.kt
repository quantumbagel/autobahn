// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.banners.BannerSlot
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.ThemeResolver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCenterStateTest {
    private val document = StarterLayouts.document(StarterLayout.MEDIA_VEHICLE)

    private fun home(theme: ThemeRef) =
        HomeUiState(DisplayProfiles.TABLET, ready = true, document = document.copy(theme = theme))

    @Test
    fun everyTapOnNightChangesWhatIsDrawnAndTheSecondEndsTheOverride() {
        for (mode in listOf(ThemeMode.AUTO, ThemeMode.DAY, ThemeMode.NIGHT)) for (hostDark in listOf(true, false)) {
            val theme = ThemeRef(mode)
            val saved = ThemeResolver.appearance(mode, hostDark)
            val controls = TemporaryControls()
            fun drawn() = ThemeResolver.appearance(theme.withNight(controls.night.value).mode, hostDark)
            assertEquals(saved, drawn())

            controls.showNight(drawn() != Appearance.NIGHT, saved)
            assertTrue("$mode $hostDark", drawn() != saved)

            controls.showNight(drawn() != Appearance.NIGHT, saved)
            assertEquals("$mode $hostDark", saved, drawn())
            assertNull("the saved theme decides again", controls.night.value)
        }
    }

    @Test
    fun anAutomaticThemeThatCaughtUpWithTheOverrideCanStillBeSwitched() {
        val controls = TemporaryControls()
        controls.showNight(true, saved = Appearance.DAY)
        // Dusk: the saved theme is night by itself now.
        controls.showNight(false, saved = Appearance.NIGHT)
        assertEquals(false, controls.night.value)
    }

    @Test
    fun nightTouchesTheModeOnlyAndNeverHighContrast() {
        val theme = ThemeRef(ThemeMode.DAY, accent = "#E0A100", textScale = 1.2, wallpaper = "sea")
        assertEquals(theme.copy(mode = ThemeMode.NIGHT), theme.withNight(true))
        assertSame(theme, theme.withNight(null))

        val contrast = theme.copy(mode = ThemeMode.HIGH_CONTRAST)
        assertSame(contrast, contrast.withNight(false))
        val controls = TemporaryControls()
        controls.showNight(false, saved = Appearance.HIGH_CONTRAST)
        assertNull(controls.night.value)
    }

    @Test
    fun aPauseHidesBannersButKeepsTheListAndNothingPopsUpLate() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(restricted = false)
        val controls = TemporaryControls { slot.visible.value }
        controls.pauseBanners(true)
        slot.post("a", "app", previews = true) { "during the pause" }
        val during = requireNotNull(slot.visible.value)
        assertFalse(controls.mayPopUp(during))
        assertEquals(listOf(during), slot.history.value)
        assertEquals(1, slot.unread.value)

        controls.pauseBanners(false)
        assertFalse("it is in the list already", controls.mayPopUp(during))
        slot.post("b", "app", previews = true) { "after it" }
        assertTrue(controls.mayPopUp(requireNotNull(slot.visible.value)))
        assertEquals(2, slot.history.value.size)
        detach()
    }

    @Test
    fun switchingBannersOnWithoutAPauseLeavesTheCurrentOneUp() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(restricted = false)
        val controls = TemporaryControls { slot.visible.value }
        slot.post("a", "app", previews = true) { "hello" }
        controls.reset()
        assertTrue(controls.mayPopUp(requireNotNull(slot.visible.value)))
        detach()
    }

    @Test
    fun overridesEndWithTheThemeOrTheCarSessionTheyWereMadeFor() = runTest {
        val controls = TemporaryControls()
        val home = MutableStateFlow(home(ThemeRef(ThemeMode.DAY)))
        val car = MutableStateFlow(CarStatus())
        backgroundScope.launch { controls.follow(home, car) }
        runCurrent()

        controls.showNight(true, saved = Appearance.DAY)
        controls.pauseBanners(true)
        home.value = home(ThemeRef(ThemeMode.DAY, accent = "#E0A100"))
        car.value = CarStatus(CarLinkPhase.CONNECTED)
        runCurrent()
        assertEquals("another accent or a new session ends nothing", true, controls.night.value)
        assertTrue(controls.bannersPaused.value)

        car.value = CarStatus(CarLinkPhase.LOST)
        runCurrent()
        assertEquals("the link can come back", true, controls.night.value)
        assertTrue(controls.bannersPaused.value)

        home.value = home(ThemeRef(ThemeMode.AUTO))
        runCurrent()
        assertNull("the person chose another theme", controls.night.value)
        assertTrue(controls.bannersPaused.value)

        controls.showNight(true, saved = Appearance.DAY)
        car.value = CarStatus(CarLinkPhase.NONE)
        runCurrent()
        assertNull(controls.night.value)
        assertFalse(controls.bannersPaused.value)
    }

    @Test
    fun aCarsOwnDayOrNightEndsNightTooAndItsLayoutAloneDoesNot() = runTest {
        val controls = TemporaryControls()
        val phone = MutableStateFlow(home(ThemeRef(ThemeMode.DAY)))
        val onCar = MutableStateFlow(HomeUiState(DisplayProfiles.WIDE_CAR))
        backgroundScope.launch { controls.follow(phone, MutableStateFlow(CarStatus(CarLinkPhase.CONNECTED)), onCar) }
        runCurrent()
        controls.showNight(true, saved = Appearance.DAY)
        onCar.value = home(ThemeRef(ThemeMode.DAY))
        runCurrent()
        assertEquals("its layout is there now, in the phone's day", true, controls.night.value)
        onCar.value = home(ThemeRef(ThemeMode.AUTO))
        runCurrent()
        assertNull("an automation chose for the car", controls.night.value)
    }
}
