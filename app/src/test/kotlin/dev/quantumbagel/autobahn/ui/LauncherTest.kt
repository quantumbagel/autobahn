// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.NamedScreen
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.guest.Claim
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.DriveStatus
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.panes.AppPaneSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherTest {
    @Test
    fun anImeReportingTheWholeTabletCannotCollapseTheSheet() {
        assertTrue(usableIme(320, 800))
        assertTrue(usableIme(56, 800))
        assertFalse(usableIme(0, 800))
        assertFalse(usableIme(800, 800))
        assertFalse(usableIme(800, 400))
    }

    @Test
    fun tabletAppsFillTheAreaBesideTheRailAndNeverFlyUpFromHome() {
        assertTrue(SheetPlacement.TABLET_APPS.fillsContent)
        assertTrue(SheetPlacement.OVERVIEW.fillsContent)
        assertFalse(SheetPlacement.APPS.fillsContent)
        assertFalse(SheetPlacement.TASK.fillsContent)
        for (replaces in listOf(false, true)) {
            assertEquals(SheetArrival.PAGE, sheetArrival(SheetPlacement.TABLET_APPS, replaces))
        }
    }

    @Test
    fun onlyTabletWindowsGetTheWiderLauncherAndTheGridKeepsRoomForFourColumns() {
        assertEquals(SheetPlacement.TABLET_APPS, launcherPlacement(1280.dp, 800.dp, onCar = false))
        assertEquals(SheetPlacement.TABLET_APPS, launcherPlacement(600.dp, 960.dp, onCar = false))
        assertEquals(SheetPlacement.APPS, launcherPlacement(1280.dp, 800.dp, onCar = true))
        assertEquals(SheetPlacement.APPS, launcherPlacement(840.dp, 390.dp, onCar = false))
        assertEquals(SheetPlacement.APPS, launcherPlacement(480.dp, 900.dp, onCar = false))
        assertEquals(216.dp, launcherSideWidth(800.dp, 500.dp, 1f))
        assertNull(launcherSideWidth(740.dp, 500.dp, 1f))
        assertNull(launcherSideWidth(520.dp, 800.dp, 1f))
        assertNull(launcherSideWidth(800.dp, 500.dp, 1.5f))
        assertNull(launcherSideWidth(800.dp, 200.dp, 1f))
        assertNull("Overview, Talk, Settings and App options in one column", launcherSideWidth(800.dp, 280.dp, 1f))
    }

    @Test
    fun searchOnlyOffersTypingForLargeLocalLibrariesWhenParkedOrOffTrip() {
        val parked = DriveStatus(restricted = false, summary = "Parked", simulated = false)
        assertFalse(canSearchApps(15, false, parked))
        assertTrue(canSearchApps(16, false, parked))
        assertFalse(canSearchApps(100, true, parked))
        assertFalse(canSearchApps(100, false, parked.copy(restricted = true)))
        assertFalse(canSearchApps(100, false, parked.copy(homeRestricted = true)))
    }

    @Test
    fun searchingByLabelOrPackagePreservesOrderAndClearingReturnsTheOriginalLibrary() {
        val installed = listOf(
            LaunchableApp("org.example.maps", "Navigation"), LaunchableApp("test.music", "Music"),
            LaunchableApp("test.road", "Road Maps"), LaunchableApp("local.maps", "Road Maps"),
        )
        val apps = launcherOrder(installed, listOf("local.maps"))
        assertSame(apps, matchingApps(apps, "   "))
        assertEquals(listOf(installed[3], installed[0], installed[2]), matchingApps(apps, " MaPS "))
        assertEquals(listOf(installed[3], installed[2]), matchingApps(apps, "road maps"))
        assertEquals(listOf(installed[0]), matchingApps(apps, "org.EXAMPLE"))
        assertTrue(matchingApps(apps, "not installed").isEmpty())
        assertSame(apps, matchingApps(apps, ""))
    }

    @Test
    fun duplicateNamesStayDistinctEvenWhenBothPackageNamesEndTheSameWay() {
        val apps = listOf(
            LaunchableApp("a.maps", "Atlas"), LaunchableApp("b.maps", " atlas "),
            LaunchableApp("a.home", "Radio"), LaunchableApp("b.car", "Radio"), LaunchableApp("clock", "Clock"),
        )
        val hints = duplicateAppHints(apps)
        assertEquals(mapOf("a.maps" to "a.maps", "b.maps" to "b.maps", "a.home" to "home", "b.car" to "car"), hints)
        assertEquals(hints, duplicateAppHints(apps.reversed()))
    }

    @Test
    fun onlyConfirmedLocalWindowsAndKeptGuestsAreMarkedRunning() {
        val layout = StarterLayouts.layout(StarterLayout.TWO_APPS)
        val pane = layout.ids.first()
        val app = PaneContent.App("test.maps", HostingMode.EMBEDDED)
        val doc = ScreenDocument(layout = layout.withContent(pane, app).minimizing(pane))
        val slot = AppPaneSlot(pane, 1, 1, app, PaneState.INTERACTIVE, null)
        val ui = HomeUiState(DisplayProfiles.TABLET, document = doc, appWindowsOn = true, appPanes = mapOf(pane to slot))
        assertEquals(setOf("test.maps"), ui.runningPackages(null))
        for (state in PaneState.entries - PaneState.INTERACTIVE) {
            assertTrue(ui.copy(appPanes = mapOf(pane to slot.copy(state = state))).runningPackages(null).isEmpty())
        }
        assertTrue(ui.copy(appWindowsOn = false).runningPackages(null).isEmpty())
        assertTrue(ui.copy(appPanes = emptyMap()).runningPackages(null).isEmpty())
        assertTrue(ui.copy(document = doc.copy(layout = layout)).runningPackages(null).isEmpty())
        val kept = Guest(Claim(0, false), "test.music", "Music", BannerTarget.AUTO, Stage.HIDDEN, 2)
        assertEquals(setOf("test.maps", "test.music"), ui.runningPackages(kept))
        assertEquals(setOf("test.maps"), ui.runningPackages(kept.copy(stage = Stage.STARTING)))
        assertEquals(setOf("test.maps"), ui.runningPackages(kept.copy(stage = Stage.FAILED)))
        assertTrue(ui.copy(appsOnCar = true, appsElsewhere = setOf(pane)).runningPackages(kept).isEmpty())
    }

    @Test
    fun pinsComeFirstWithoutReorderingTheRestOrInventingMissingApps() {
        val installed = listOf("clock", "maps", "music", "notes").map { LaunchableApp(it, it) }
        val ordered = launcherOrder(installed, listOf("music", "gone", "maps", "music"))
        assertEquals(listOf("music", "maps", "clock", "notes"), ordered.map { it.packageName })
        assertEquals(installed, launcherOrder(installed, emptyList()))
    }

    @Test
    fun overviewUsesLiveGeometryOnceAndMatchesOtherPreviewsByNameNotPosition() {
        val live = StarterLayouts.layout(StarterLayout.MEDIA_VEHICLE)
        val pair = StarterLayouts.layout(StarterLayout.TWO_APPS)
        val single = StarterLayouts.layout(StarterLayout.ONE_APP)
        val rows = overviewLayouts(
            ScreenDocument(layout = live, activeScreen = "drive"),
            listOf(NamedScreen("Work", pair), NamedScreen("Drive", single), NamedScreen("Park", single)),
        )
        assertEquals(
            listOf(
                OverviewLayout("Drive", live, current = true, changed = true),
                OverviewLayout("Work", pair, current = false),
                OverviewLayout("Park", single, current = false),
            ), rows,
        )
    }

    @Test
    fun unnamedCurrentLayoutIsVisibleWithoutSavedScreens() {
        val doc = StarterLayouts.document(StarterLayout.CLOCK_MEDIA)
        assertEquals(
            listOf(OverviewLayout(null, doc.layout, current = true)),
            overviewLayouts(doc, emptyList()),
        )
    }

    @Test
    fun missingActiveScreenCannotAddDeletedActionsOrHideNewNames() {
        val doc = StarterLayouts.document(StarterLayout.ONE_APP).copy(activeScreen = "Deleted")
        assertEquals(
            listOf(OverviewLayout(null, doc.layout, true), OverviewLayout("New", doc.layout, false)),
            overviewLayouts(doc, listOf(NamedScreen("New", doc.layout))),
        )
    }
}
