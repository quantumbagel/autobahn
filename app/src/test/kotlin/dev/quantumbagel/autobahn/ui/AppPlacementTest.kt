// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.render.RenderModelMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPlacementTest {
    private val solver = LayoutSolver()
    private val tablet = DisplayProfiles.TABLET
    private val app = LaunchableApp("test.maps", "Maps")
    private val content = PaneContent.App(app.packageName, HostingMode.EMBEDDED, app.label)
    private val doc = DefaultScreens.builtIn().copy(rail = RailConfig())
    private val ui = HomeUiState(tablet, document = doc, appInteraction = true, appWindowsOn = true)

    @Test
    fun onlyAnUnscaledLocalTabletDashboardCanUsePhysicalTargets() {
        val page = SheetPlacement.TABLET_APPS
        assertTrue(ui.canPlaceLive(tablet, tablet, page))
        assertFalse(ui.canPlaceLive(tablet, tablet, SheetPlacement.APPS))
        assertFalse(ui.canPlaceLive(tablet.copy(name = "Forced"), tablet, page))
        assertFalse(ui.canPlaceLive(tablet, tablet.copy(widthPx = tablet.widthPx - 1), page))
        assertFalse(ui.canPlaceLive(tablet, tablet.copy(densityDpi = 240), page))
        for (blocked in listOf(
            ui.copy(drive = ui.drive.copy(homeRestricted = true)), ui.copy(editing = true),
            ui.copy(drive = ui.drive.copy(restricted = true)), ui.copy(sheetOnCar = true),
            ui.copy(carKey = "car"), ui.copy(appsElsewhere = null),
            ui.copy(appWindowsOn = false), ui.copy(appInteraction = false), ui.copy(appsOnCar = true),
            ui.copy(displayProblems = listOf("no room")), ui.copy(document = null),
            ui.copy(document = doc.copy(fullscreen = doc.layout.ids.first())),
        )) assertFalse(blocked.canPlaceLive(tablet, tablet, page))
    }

    @Test
    fun livePlacementRequiresTheActualRailAndSpaceForTheToolbarAboveTheActions() {
        for (dock in DockPosition.entries) {
            val solved = solver.solve(doc.copy(rail = RailConfig(dock)), tablet)
            val edge = railEdge(solved, 1f, tablet.widthDp.dp, tablet.heightDp.dp)
            assertTrue(dock.name, solved.fitsPlacement(edge, 1f))
            assertFalse(solved.fitsPlacement(edge.copy(thickness = edge.thickness + 8.dp), 1f))
            assertFalse(solved.fitsPlacement(RailEdge(), 1f))
            assertFalse(solved.fitsPlacement(edge, 4f))
            val first = solved.panes.minBy { it.boundsDp.y }
            val short = first.copy(boundsDp = first.boundsDp.copy(height = 130.0))
            assertFalse(solved.copy(panes = listOf(short)).fitsPlacement(edge, 1f))
        }
    }

    @Test
    fun targetsUseTheRenderedCellsAcrossDocksAndExcludeDividersMinimizedWindowsAndRailGutters() {
        val mapper = RenderModelMapper(solver)
        val first = doc.layout.ids.first()
        val layout = doc.layout.withContent(first, content.copy(packageName = "test.music"))
            .minimizing(doc.layout.ids.last())
        for (dock in DockPosition.entries) {
            val shown = doc.copy(layout = layout, rail = RailConfig(dock))
            val solved = solver.solve(shown, tablet)
            val targets = AppTargets(app, shown, solved)
            val model = mapper.build(shown, tablet)
            assertEquals(model.panes.map { it.id }, targets.panes.map { it.id })
            assertFalse(targets.panes.any { layout.isMinimized(it.id) })
            for (pane in model.panes) {
                val rect = pane.bounds.toPx(tablet.density)
                val choose = EditIntent.ChooseContent(pane.id, content)
                assertEquals(choose, targets.drop(rect.left, rect.top))
                assertEquals(choose, targets.drop(rect.right - 1, rect.bottom - 1))
            }
            for (divider in solved.dividers) {
                assertNull(targets.drop(divider.boundsPx.left, divider.boundsPx.top))
            }
            val rail = solved.rail.boundsPx
            val pin = EditIntent.Pin(app.packageName, app.label)
            assertEquals(pin, targets.drop(rail.left, rail.top))
            assertEquals(pin, targets.drop(rail.right - 1, rail.bottom - 1))
            assertNull(targets.drop(-1, -1))
            if (dock == DockPosition.START) assertNull(targets.drop(rail.right, 0))
        }
    }

    @Test
    fun existingAppsCannotBeDuplicatedAndFullOrAlreadyPinnedRailsAreNotTargets() {
        val pane = doc.layout.ids.first()
        val existing = doc.copy(layout = doc.layout.withContent(pane, content).minimizing(pane))
        val targets = AppTargets(app, existing, solver.solve(existing, tablet))
        assertTrue(targets.panes.isEmpty())
        assertTrue(targets.pin != null)
        val full = List(solver.solve(doc, tablet).rail.pinLimit) { Shortcut("test.other$it") }
        for (pins in listOf(full, listOf(Shortcut(app.packageName)))) {
            val pinned = doc.copy(rail = RailConfig(shortcuts = pins))
            val solved = solver.solve(pinned, tablet)
            val noPin = AppTargets(app, pinned, solved)
            assertNull(noPin.pin)
            assertEquals("only a full rail is said to be full", pins === full, noPin.railFull)
            assertNull(noPin.drop(solved.rail.boundsPx.left, solved.rail.boundsPx.top))
            assertTrue(noPin.panes.isNotEmpty())
        }
    }

    @Test
    fun verticalScrollAndCancelledOrShortDragsDoNotEdit() {
        assertTrue(startsAppDrag(-18f, 3f))
        assertFalse(startsAppDrag(4f, -12f))
        assertFalse(startsAppDrag(10f, 10f))
        assertFalse(startsAppDrag(16f, 10f))
        assertFalse(armsAppDrop(Offset(18f, 120f), 48f))
        assertFalse(armsAppDrop(Offset(47f, 12f), 48f))
        assertFalse(armsAppDrop(Offset(50f, 32f), 48f))
        assertTrue(armsAppDrop(Offset(-50f, 12f), 48f))
        val edits = mutableListOf<EditIntent>()
        val solved = solver.solve(doc, tablet)
        val drag = LauncherDrag(doc, solved) { edits += it }
        val pane = solved.panes.first()
        val point = Offset(pane.boundsPx.left.toFloat(), pane.boundsPx.top.toFloat())
        assertTrue(drag.begin(app))
        drag.move(point, armed = false)
        drag.finish(commit = true)
        assertTrue(drag.begin(app))
        drag.move(point, armed = true)
        drag.finish(commit = false)
        assertTrue(edits.isEmpty())
        assertNull(drag.held)
        assertTrue(drag.begin(app))
        drag.move(point, armed = true)
        drag.finish(commit = true)
        assertEquals(listOf(EditIntent.ChooseContent(pane.id, content)), edits)
    }
}
