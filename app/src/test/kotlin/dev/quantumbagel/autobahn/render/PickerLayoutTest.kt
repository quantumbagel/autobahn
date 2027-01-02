// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerLayoutTest {
    @Test
    fun choosingAnEdgeBeforeRotatingLeavesRoomForOneWholeAppAndItsName() {
        val apps = (1..60).map { DeskApp(PaneContent.App("app.$it"), "Maps $it", open = true, canAddHere = true) }
        val phones = listOf(360, 400, 411).flatMap { width ->
            listOf(DisplayProfile("portrait", width, 780, 160), DisplayProfile("landscape", 780, width, 160))
        }
        val small = DisplayProfile("small split screen", 400, 320, 160)
        val compact = FarPlan(LayoutSolver().solve(DefaultScreens.empty().copy(rail = RailConfig(DockPosition.START)), small).contentDp, DockPosition.START)
        for (font in listOf(1f, 2f)) {
            val run = AppRun(compact, apps, emptyList(), true, HEAD_DP, font = font, controls = 112.0)
            val first = run.cells.first()
            assertTrue("compact app and name at $font", first.height >= run.icon + 17 + 22 * font * first.lines)
            assertTrue("header at $font", run.tab >= 56 && (run.twoLines || 2 * run.tab + run.controls + run.newWidth <= run.area.width))
        }
        val solver = LayoutSolver()
        for (profile in phones + listOf(DisplayProfiles.COMPACT, DisplayProfiles.WIDE_CAR)) for (dock in DockPosition.entries) {
            val layout = solver.solve(DefaultScreens.empty().copy(rail = RailConfig(dock)), profile)
            val side = dock != DockPosition.BOTTOM
            val places = edgePlaces(layout.rail.boundsDp, side)
            val minimum = if (side && profile.heightDp >= 456) 76 else 56
            assertTrue(places.values.all { minOf(it.width, it.height) >= minimum })
            for (members in listOf(1, 4)) {
                val plan = FarPlan(layout.contentDp, dock, members)
                assertEquals(dock, plan.rail.dock)
                val buttons = plan.buttonCells(members, shut = true)
                assertEquals(members + 1, buttons.size)
                for ((i, a) in buttons.withIndex()) {
                    assertTrue(a.width >= 56 && a.height >= 56)
                    assertTrue(buttons.drop(i + 1).none { b ->
                        a.x < b.right - 0.01 && b.x < a.right - 0.01 && a.y < b.bottom - 0.01 && b.y < a.bottom - 0.01
                    })
                }
                for (font in listOf(1f, 1.5f, 2f)) {
                    val run = AppRun(plan, apps, emptyList(), true, HEAD_DP, font = font, controls = 112.0)
                    val at = "${profile.label}, $dock, $members windows, $font"
                    val first = run.cells.first()
                    assertTrue(at, first.height >= run.icon + 17 + 22 * font * first.lines)
                    assertTrue(at, run.view.height >= first.height && run.view.width >= run.cellWidth)
                    assertTrue(at, run.tab >= 56 && run.view.width / openColumns(run, font) >= run.openActions(first.app) + 56)
                    assertTrue(at, run.twoLines || run.view.x + 2 * run.tab + run.controls <= newSetAt(plan, run).x + 0.01)
                }
            }
        }
    }
}
