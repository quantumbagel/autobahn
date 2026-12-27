// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.guest.Claim
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.guest.guestName
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppOptionsTest {
    private val app = LaunchableApp("test.maps", "Maps")
    private val content = PaneContent.App(app.packageName, HostingMode.EMBEDDED, app.label)
    private val doc = DefaultScreens.builtIn()
    private val first = doc.layout.ids[0]
    private val second = doc.layout.ids[1]

    private fun choices(
        windowsOn: Boolean = true, here: Boolean = true, hasWindow: Boolean = false, minimized: Boolean = false,
        behind: Boolean = false,
    ) = appChoices(windowsOn, here, hasWindow, minimized, behind)

    @Test
    fun onlyChoicesThatDoSomethingAreOffered() {
        val full = listOf(AppChoice.FULL, AppChoice.FULL_NO_RAIL)
        assertEquals(listOf(AppChoice.PLACE, AppChoice.TEMPORARY) + full, choices())
        assertEquals("closing already shows it", full, choices(hasWindow = true))
        assertEquals(listOf(AppChoice.SHOW) + full, choices(hasWindow = true, behind = true))
        assertEquals(listOf(AppChoice.RESTORE), choices(hasWindow = true, minimized = true, behind = true))
        assertTrue(choices(windowsOn = false).isEmpty())
    }

    @Test
    fun whileTheOtherDisplayRunsTheAppsOnlyTheLayoutCanBeChanged() {
        assertEquals(listOf(AppChoice.PLACE), choices(here = false))
        assertTrue(choices(here = false, hasWindow = true, behind = true).isEmpty())
        assertEquals(listOf(AppChoice.RESTORE), choices(here = false, hasWindow = true, minimized = true))
    }

    @Test
    fun aPinThatWouldNotShowIsToldFromOneTheRailRefuses() {
        fun room(profile: DisplayProfile, pins: Int) = pinRoom(
            doc.copy(rail = RailConfig(DockPosition.START, List(pins) { Shortcut("test.app$it") })), LayoutSolver(), profile,
        )
        assertEquals(PinRoom.FREE, room(DisplayProfiles.COMPACT, 3))
        assertEquals(PinRoom.FULL, room(DisplayProfiles.COMPACT, 4))
        val short = DisplayProfile("Short", 800, 360, 160)
        assertEquals(PinRoom.FREE, room(short, 1))
        assertEquals(PinRoom.HIDDEN, room(short, 2))
        assertEquals(PinRoom.FULL, room(short, 3))
    }

    @Test
    fun choosingAnAppThatHasAWindowNeverAsksForASecondOne() {
        val placed = doc.copy(layout = doc.layout.withContent(first, content))
        assertEquals(listOf(app.placeIn(second)), pickIntents(doc, second, app))
        assertEquals(listOf(app.placeIn(second)), pickIntents(null, second, app))
        assertEquals("its own window", listOf(app.placeIn(first)), pickIntents(placed, first, app))
        assertEquals(
            listOf(EditIntent.SwapPanes(second, first), ShellIntent.CloseSheet), pickIntents(placed, second, app),
        )
        assertEquals(
            listOf(EditIntent.RestorePane(first)),
            pickIntents(placed.copy(layout = placed.layout.minimizing(first)), second, app),
        )
        assertEquals(
            listOf(EditIntent.Fullscreen(first), ShellIntent.CloseSheet),
            pickIntents(placed.copy(fullscreen = second), second, app),
        )
    }

    @Test
    fun moreWaysToOpenGoesBackToAppsAndNeverRoundInACircle() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val place = Sheet.PlaceApp(app.packageName, app.label)
        val options = Sheet.WindowOptions(app)
        f.send(ShellIntent.OpenSheet(Sheet.HomeMenu), ShellIntent.OpenSheet(place))
        f.send(ShellIntent.Back, ShellIntent.OpenSheet(options), ShellIntent.OpenSheet(place))
        runCurrent()
        assertEquals(listOf(Sheet.HomeMenu, options), f.state.sheetParents)
        for (step in listOf(place, options, Sheet.HomeMenu)) {
            assertEquals(step, f.state.sheet)
            f.send(ShellIntent.Back)
            runCurrent()
        }
        assertNull(f.state.sheet)
        // From a pin there is nothing under placement.
        f.send(ShellIntent.OpenSheet(place), ShellIntent.Back, ShellIntent.OpenSheet(options))
        runCurrent()
        assertEquals(options, f.state.sheet)
        assertTrue(f.state.sheetParents.isEmpty())
    }

    @Test
    fun aTemporaryWindowIsNeverNamedAfterItsPackage() {
        val guest = Guest(Claim(0, true), "test.messages", "messages", BannerTarget.AUTO, Stage.LIVE, 1)
        assertNull(guestName(guest, emptyMap()))
        assertNull(guestName(guest.copy(label = guest.packageName), emptyMap()))
        assertEquals("Chat", guestName(guest.copy(label = "Chat"), emptyMap()))
        val listed = mapOf(guest.packageName to LaunchableApp(guest.packageName, "Messages"))
        assertEquals("Messages", guestName(guest, listed))
    }
}
