// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FitValidatorTest {
    private val fit = FitValidator(TileRegistry.builtIn())
    private val cars = listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)

    @Test
    fun aLayoutThatFitsWideButNotCompactNamesThePaneTheDisplayAndWhy() {
        val d = rowDoc(tile("clock"), app("org.example.music", label = "Music"), tile("vehicle"))
        assertEquals(emptyList<Any>(), fit.validate(d, listOf(DisplayProfiles.WIDE_CAR)))
        val problem = fit.validate(d, cars).single()
        assertEquals(ProblemCode.TOO_SMALL, problem.code)
        assertEquals(id("b"), problem.pane)
        assertEquals("Compact car", problem.profile)
        assertEquals("Music needs more room on Compact car.", problem.detail)
        // The numbers the sentence no longer carries: the room it would get, and what an app window needs.
        assertEquals(224.0, LayoutSolver().solve(d, DisplayProfiles.COMPACT).pane(id("b"))!!.boundsDp.width, 0.01)
        assertEquals(DpSize(280.0, 200.0), fit.minimumFor(app("org.example.music", label = "Music"), ThemeRef()))
    }

    @Test
    fun aSeparateCompactArrangementMakesTheSameScreenFitBoth() {
        val panes = listOf(pane("a", tile("clock")), pane("b", app("org.example.music")), pane("c", tile("vehicle")))
        val d = doc(
            panes,
            wide = row(leaf("a"), leaf("b"), leaf("c")),
            compact = column(row(leaf("a"), leaf("c")), leaf("b"))
        )
        assertEquals(emptyList<Any>(), fit.validate(d, cars))
    }

    @Test
    fun shortcutsNeedLessRoomThanRunningApps() {
        val running = rowDoc(tile("clock"), app("org.example.music"), tile("vehicle"))
        val shortcut = rowDoc(tile("clock"), app("org.example.music", HostingMode.SHORTCUT), tile("vehicle"))
        assertEquals(1, fit.validate(running, listOf(DisplayProfiles.COMPACT)).size)
        assertEquals(0, fit.validate(shortcut, listOf(DisplayProfiles.COMPACT)).size)
    }

    @Test
    fun largerTextRaisesTileMinimums() {
        val panes = listOf(pane("a", tile("counter")), pane("b", tile("counter")), pane("c", tile("counter")))
        val d = doc(panes, column(leaf("a"), leaf("b"), leaf("c")))
        assertEquals(emptyList<Any>(), fit.validate(d, listOf(DisplayProfiles.COMPACT)))
        val bigText = d.copy(theme = ThemeRef(textScale = 1.5))
        assertEquals(
            3,
            fit.validate(bigText, listOf(DisplayProfiles.COMPACT)).count { it.code == ProblemCode.TOO_SMALL })
    }

    @Test
    fun aRailWithMoreItemsThanTouchTargetsIsCrowded() {
        val short = DisplayProfile("Short", 360, 300, 160)
        val full =
            rowDoc(tile("clock")).copy(rail = RailConfig(shortcuts = (1..4).map { Shortcut("org.example.app$it") }))
        val problem = fit.validate(full, listOf(short)).single { it.code == ProblemCode.RAIL_CROWDED }
        assertEquals("Too many shortcuts for Short. Unpin one.", problem.detail)
        val rail = LayoutSolver().solve(full, short).rail
        // Even a document that fails fit must not draw undersized targets while the user repairs it.
        assertEquals(3, rail.items.size)
        assertEquals(75.0, rail.clockDp.height, 0.01)
        assertTrue(rail.items.all { it.boundsDp.height >= PaneMinimums.TOUCH_TARGET_DP })
        assertTrue(fit.validate(rowDoc(tile("clock")), listOf(short)).none { it.code == ProblemCode.RAIL_CROWDED })
    }

    @Test
    fun unknownTilesAndBrokenStructureAreReportedBeforeGeometry() {
        val unknown = rowDoc(tile("teleporter"))
        assertEquals(listOf(ProblemCode.UNKNOWN_TILE), fit.validate(unknown, cars).map { it.code })
    }

    @Test
    fun minimumAlongAnAxisAddsAlongTheSplitAndTakesTheLargestAcross() {
        val d = rowDoc(tile("clock"), app("org.example.music"))
        val root = d.layout.wide
        assertEquals(
            160.0 + 8.0 + 280.0,
            fit.minimumAlong(root, dev.quantumbagel.autobahn.core.screen.Axis.ROW, d.layout, d.theme),
            1e-9
        )
        assertEquals(
            200.0,
            fit.minimumAlong(root, dev.quantumbagel.autobahn.core.screen.Axis.COLUMN, d.layout, d.theme),
            1e-9
        )
    }
}
