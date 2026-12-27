// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.display.AppOpenMode
import dev.quantumbagel.autobahn.guest.Claim
import dev.quantumbagel.autobahn.guest.Guest
import dev.quantumbagel.autobahn.guest.Stage
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp

import dev.quantumbagel.autobahn.render.RenderModelMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopTasksTest {
    private val one = PaneId("p1")
    private val two = PaneId("p2")
    private val original = DefaultScreens.builtIn()
    private val doc = original.copy(layout = original.layout
        .withContent(one, PaneContent.App("test.one", HostingMode.EMBEDDED, "One"))
        .withContent(two, PaneContent.App("test.two", HostingMode.EMBEDDED, "Two")))
    private val ui = HomeUiState(DisplayProfiles.TABLET, document = doc)
    private val guest = Guest(Claim(0, true), "test.three", "Three", BannerTarget.AUTO, Stage.HIDDEN, 2)

    @Test fun boundedUniqueAndForgettable() {
        val history = DesktopHistory()
        repeat(15) { history.used("test.app$it") }
        history.used("test.app7")
        val names = history.packages.value
        assertEquals(12, names.distinct().size)
        assertEquals(listOf("test.app7", "test.app14"), names.take(2))
        assertEquals("test.app3", names.last())
        history.clear()
        assertTrue(history.packages.value.isEmpty())
    }

    @Test fun newBindingsWinAndRemovedAppsDoNotBecomeShortcuts() {
        val home = ui.copy(pinCandidates = listOf(LaunchableApp("test.two", "New label")))
        val tasks = desktopTasks(home, listOf("test.three", "test.gone", "test.two"), guest)
        assertEquals(listOf("test.three", "test.two", "test.one"), tasks.map { it.app.packageName })
        assertEquals(Stage.HIDDEN, tasks.first().guest)
        assertEquals("New label", tasks[1].app.label)
        val rebound = desktopTasks(ui, emptyList(), guest.copy(packageName = "test.one"))
        assertEquals(2, rebound.size)
        assertEquals(one, rebound.first().pane)
        assertNull(rebound.first().guest)
        assertEquals(2, desktopTasks(ui, emptyList(), guest.copy(stage = Stage.FAILED)).size)
    }

    @Test fun evenDashboardDefaultNeverPlacesOrReplacesContentFromRecents() {
        val tasks = desktopTasks(ui, listOf("test.four"), guest)
        for (task in tasks) for (mode in AppOpenMode.entries) {
            assertTrue(task.mode(mode) != AppOpenMode.DASHBOARD)
        }
        assertEquals(AppOpenMode.TEMPORARY, tasks.first().mode(AppOpenMode.DASHBOARD))
        assertEquals(AppOpenMode.EXPANDED, tasks.single { it.pane == one }.mode(AppOpenMode.DASHBOARD))
        assertEquals(AppOpenMode.IMMERSIVE, tasks.first().mode(AppOpenMode.IMMERSIVE))
    }

    @Test fun quickSwitchKeepsOriginalDocumentAndOtherPaneMeasuredButOutsideHitArea() {
        val mapper = RenderModelMapper(LayoutSolver(CompatProfiles.builtIn()))
        for (profile in DisplayProfiles.ALL) {
            val base = mapper.build(doc, profile)
            val front = mapper.switchTo(base, two, "test.two", false)
            assertSame(doc, front.document)
            assertNull(doc.fullscreen)
            assertEquals(base.content, front.pane(two)!!.bounds)
            assertEquals(base.pane(one)!!.bounds.size, front.pane(one)!!.bounds.size)
            assertTrue(front.pane(one)!!.bounds.bottom < 0)
            assertTrue(front.dividers.isEmpty())
            assertSame(base, mapper.switchTo(base, two, "test.changed", true))
            val full = mapper.switchTo(base, one, "test.one", true)
            assertEquals(RectDp(0.0, 0.0, base.widthDp, base.heightDp), full.pane(one)!!.bounds)
            assertEquals(base.rail, full.rail)
        }
    }

    @Test fun fullRailKeepsStatusAndHomeAvailableWhenSwitchingTasks() {
        val mapper = RenderModelMapper(LayoutSolver())
        for (dock in DockPosition.entries) {
            val pins = (1..4).map { Shortcut("test.app$it") }
            val pinned = doc.copy(rail = doc.rail.copy(dock = dock, autoDock = false, shortcuts = pins))
            val base = mapper.build(pinned, DisplayProfiles.COMPACT)
            val rail = mapper.switchTo(base, two, "test.two", false).rail
            assertEquals(base.rail, rail)
            assertEquals(listOf(RailItem.Back, RailItem.Home), rail.items.takeLast(2).map { it.item })
            val first = rail.items.first().bounds
            if (rail.vertical) assertTrue(rail.clock.bottom <= first.y + 1e-9)
            else assertTrue(rail.clock.right <= first.x + 1e-9)
        }
    }
}
