// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneMinimums
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderModelMapperTest {
    private val solver = LayoutSolver(CompatProfiles.builtIn())
    private val mapper = RenderModelMapper(solver)
    private val doc = DefaultScreens.builtIn()

    @Test
    fun anAppsInsetsAreOnTheSameSidesInEveryLanguage() {
        val insets = RectDp(120.0, 10.0, 500.0, 300.0).insetIn(RectDp(100.0, 8.0, 560.0, 310.0))
        for (direction in LayoutDirection.entries) {
            assertEquals(20.dp, insets.calculateLeftPadding(direction))
            assertEquals(40.dp, insets.calculateRightPadding(direction))
        }
        assertEquals(2.dp to 8.dp, insets.calculateTopPadding() to insets.calculateBottomPadding())
        val none = RectDp(0.0, 0.0, 10.0, 10.0).insetIn(RectDp(5.0, 5.0, 2.0, 2.0))
        assertEquals("never negative", 0.dp, none.calculateLeftPadding(LayoutDirection.Ltr))
    }

    @Test
    fun everyRectangleComesStraightFromTheCoreSolver() {
        for (profile in DisplayProfiles.ALL) {
            val solved = solver.solve(doc, profile)
            val model = mapper.build(doc, profile)
            assertEquals(solved.panes.map { it.id to it.boundsDp }, model.panes.map { it.id to it.bounds })
            assertEquals(solved.panes.map { it.surfaceDp }, model.panes.map { it.surface })
            assertEquals(solved.rail.boundsDp, model.rail.bounds)
            assertEquals(solved.rail.clockDp, model.rail.clock)
            assertEquals(
                solved.rail.items.map { it.item to it.boundsDp },
                model.rail.items.map { it.item to it.bounds })
            assertEquals(solved.dividers.map { it.ref to it.boundsDp }, model.dividers.map { it.ref to it.bounds })
            assertEquals(solved.contentDp, model.content)
        }
    }

    @Test
    fun visibleCommandsAreShortcutsThenBackAndHome() {
        val pinned = doc.copy(rail = doc.rail.copy(shortcuts = listOf(Shortcut("com.example.music", "Music"))))
        val items = mapper.build(pinned, DisplayProfiles.WIDE_CAR).rail.items.map { it.item }
        assertEquals(
            listOf(RailItem.App(Shortcut("com.example.music", "Music")), RailItem.Back, RailItem.Home),
            items,
        )

    }

    @Test
    fun clockAndHomeStayPutWhenTheClockTileIsHidden() {
        val profile = DisplayProfiles.WIDE_CAR
        val dashboard = mapper.build(doc, profile)
        assertEquals(0.0, dashboard.rail.clock.y, 0.0)
        val other =
            dashboard.panes.first { (it.kind as? PaneKind.Tile)?.tileId != dev.quantumbagel.autobahn.core.tile.BuiltInTiles.CLOCK }
        val front = mapper.build(doc.copy(fullscreen = other.id), profile)
        assertEquals(dashboard.rail, front.rail)
    }

    @Test
    fun homeAdvertisesAppsOnlyOnTheUnobstructedDashboard() {
        val model = mapper.build(doc, DisplayProfiles.WIDE_CAR)
        assertEquals(RailHome.APPS, model.railHome())
        assertEquals(RailHome.DASHBOARD, model.railHome(RailStatus(homeOpen = true)))
        assertEquals(RailHome.DASHBOARD, model.railHome(RailStatus(talkOpen = true)))
        assertEquals(RailHome.APPS, model.railHome(RailStatus(canGoBack = true)))
        assertEquals(RailHome.DASHBOARD, model.railHome(editing = true))
        assertEquals(RailHome.DASHBOARD, model.railHome(overlay = true))
        assertEquals(RailHome.DASHBOARD, model.railHome(talk = RailTalk.LISTENING))
        assertEquals(RailHome.DASHBOARD, model.railHome(talk = RailTalk.BUSY))
        val full = mapper.build(doc.copy(fullscreen = PaneId("p1")), DisplayProfiles.WIDE_CAR)
        assertEquals(RailHome.DASHBOARD, full.railHome())
    }

    @Test
    fun railTargetsAreAtLeastTheTouchMinimumOnCarProfiles() {
        val full = doc.copy(rail = doc.rail.copy(shortcuts = (1..4).map { Shortcut("com.example.app$it") }))
        for (profile in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)) {
            mapper.build(full, profile).rail.items.forEach {
                assertTrue(
                    "${profile.name}: ${it.bounds}",
                    minOf(it.bounds.width, it.bounds.height) >= PaneMinimums.TOUCH_TARGET_DP
                )
            }
        }
    }

    @Test
    fun theSolverPutsAnAutomaticRailAtTheBottomOnPortraitAndAnExplicitOneWhereChosen() {
        val phone = DisplayProfiles.PORTRAIT_PHONE
        assertEquals(DockPosition.BOTTOM, mapper.build(doc, phone).rail.dock)
        assertEquals(DockPosition.START, mapper.build(doc, DisplayProfiles.WIDE_CAR).rail.dock)
        assertEquals(DockPosition.START, mapper.build(doc, DisplayProfiles.COMPACT).rail.dock)
        val chosen = doc.copy(rail = doc.rail.copy(autoDock = false, dock = DockPosition.END))
        assertEquals(DockPosition.END, mapper.build(chosen, phone).rail.dock)
        // The portrait phone draws the portrait arrangement: one column.
        val panes = mapper.build(doc, phone).panes
        assertTrue(panes.zipWithNext().all { (a, b) -> a.bounds.bottom <= b.bounds.y })
    }

    @Test
    fun fullscreenDrawsOnePaneOverTheWholeContentArea() {
        val model = mapper.build(doc.copy(fullscreen = PaneId("p2")), DisplayProfiles.WIDE_CAR)
        assertEquals(listOf(PaneId("p2")), model.panes.map { it.id })
        assertEquals(model.content, model.panes.single().bounds)
        assertEquals(listOf(PaneId("p1"), PaneId("p3")), model.hidden)
        assertEquals(PaneId("p2"), model.fullscreen)
        assertTrue(model.dividers.isEmpty())
    }

    @Test
    fun paneKindsAreDecidedOnce() {
        val layout = doc.layout
            .withContent(PaneId("p2"), PaneContent.Empty)
            .withContent(PaneId("p3"), PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music"))
        val kinds = mapper.build(doc.copy(layout = layout), DisplayProfiles.TABLET).panes.associate { it.id to it.kind }
        assertEquals(PaneKind.Tile("clock", mapOf("format" to "system")), kinds[PaneId("p1")])
        assertEquals(PaneKind.Empty, kinds[PaneId("p2")])
        assertEquals(PaneKind.App("com.example.music", "Music"), kinds[PaneId("p3")])
        val split =
            layout.withContent(PaneId("p3"), PaneContent.App("com.example.music", HostingMode.SYSTEM_SPLIT, "Music"))
        assertEquals(
            PaneKind.External("Music"),
            mapper.build(doc.copy(layout = split), DisplayProfiles.TABLET).pane(PaneId("p3"))!!.kind,
        )
    }

    @Test
    fun theDefaultScreenFitsEveryReferenceDisplayAsDrawn() {
        val fit = FitValidator(TileRegistry.builtIn(), solver)
        for (profile in DisplayProfiles.ALL) {
            val problems = fit.validate(doc, listOf(profile))
            assertEquals("${profile.name}: $problems", emptyList<Any>(), problems)
        }
    }

    @Test
    fun railLabelsFallBackToThePackageName() {
        assertEquals("Music", RenderModelMapper.railLabel(RailItem.App(Shortcut("com.example.music", "Music"))))
        assertEquals("maps", RenderModelMapper.railLabel(RailItem.App(Shortcut("com.example.maps"))))
    }
}
