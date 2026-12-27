// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.geometry

import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutSolverTest {
    private val solver = LayoutSolver()

    @Test
    fun presetsHaveTheirDpSizesAndSizeClasses() {
        with(DisplayProfiles.WIDE_CAR) {
            assertEquals(1162.67, widthDp, 0.01)
            assertEquals(480.0, heightDp, 1e-9)
            assertEquals(SizeClass.WIDE, sizeClass)
        }
        with(DisplayProfiles.COMPACT) {
            assertEquals(800.0, widthDp, 1e-9)
            assertEquals(480.0, heightDp, 1e-9)
            assertEquals(SizeClass.COMPACT, sizeClass)
        }
        assertEquals(SizeClass.WIDE, DisplayProfiles.TABLET.sizeClass)
        assertEquals(SizeClass.COMPACT, DisplayProfiles.PORTRAIT_PHONE.sizeClass)
        assertTrue(DisplayProfiles.PORTRAIT_PHONE.heightDp > DisplayProfiles.PORTRAIT_PHONE.widthDp)
        assertEquals(240.0, DisplayProfiles.WIDE_CAR.dpToPx(160.0), 1e-9)
    }

    @Test
    fun theRailTakesItsEdgeAndPanesShareTheRestWithADividerBetween() {
        val solved = solver.solve(rowDoc(tile("clock"), tile("media")), DisplayProfiles.WIDE_CAR)
        assertEquals(RectDp(0.0, 0.0, 96.0, 480.0), solved.rail.boundsDp)
        val (a, b) = solved.panes
        val divider = solved.dividers.single()
        assertEquals(96.0, a.boundsDp.x, 1e-9)
        assertEquals(a.boundsDp.width, b.boundsDp.width, 1e-9)
        assertEquals(LayoutSolver.GAP_DP, divider.boundsDp.width, 1e-9)
        assertEquals(DisplayProfiles.WIDE_CAR.widthDp, b.boundsDp.right, 1e-9)
        // Pixel edges meet exactly: no overlap, no hairline, and the last pane reaches the display edge.
        assertEquals(solved.rail.boundsPx.right, a.boundsPx.left)
        assertEquals(a.boundsPx.right, divider.boundsPx.left)
        assertEquals(divider.boundsPx.right, b.boundsPx.left)
        assertEquals(1744, b.boundsPx.right)
        assertEquals(720, b.boundsPx.bottom)
    }

    @Test
    fun thirdsRoundToTouchingPixelEdgesAndTheSameResultEveryTime() {
        val d = rowDoc(tile("clock"), tile("trip"), tile("vehicle"))
        val first = solver.solve(d, DisplayProfiles.WIDE_CAR)
        assertEquals(first, solver.solve(d, DisplayProfiles.WIDE_CAR))
        val edges = first.panes.zip(first.dividers + listOf(null))
        for ((p, div) in edges) if (div != null) assertEquals(p.boundsPx.right, div.boundsPx.left)
        for ((div, next) in first.dividers.zip(first.panes.drop(1))) assertEquals(
            div.boundsPx.right,
            next.boundsPx.left
        )
        val widths = first.panes.map { it.boundsPx.width }
        assertTrue("px widths differ by at most one: $widths", widths.max() - widths.min() <= 1)
    }

    @Test
    fun eachDockEdgeMovesTheRailAndTheContent() {
        val p = DisplayProfiles.COMPACT
        fun solved(dock: DockPosition) = solver.solve(rowDoc(tile("clock")).copy(rail = RailConfig(dock)), p)
        assertEquals(RectDp(704.0, 0.0, 96.0, 480.0), solved(DockPosition.END).rail.boundsDp)
        assertEquals(RectDp(0.0, 0.0, 704.0, 480.0), solved(DockPosition.END).contentDp)
        assertEquals(RectDp(0.0, 76.0, 800.0, 404.0), solved(DockPosition.TOP).contentDp)
        assertEquals(RectDp(0.0, 404.0, 800.0, 76.0), solved(DockPosition.BOTTOM).rail.boundsDp)
    }

    @Test
    fun theSolverPicksTheArrangementForTheDisplaysSizeClass() {
        val d = doc(
            listOf(pane("a", tile("clock")), pane("b", tile("trip"))),
            wide = row(leaf("a"), leaf("b")),
            compact = column(leaf("a"), leaf("b"))
        )
        val wide = solver.solve(d, DisplayProfiles.WIDE_CAR)
        assertEquals(wide.pane(id("a"))!!.boundsDp.y, wide.pane(id("b"))!!.boundsDp.y, 1e-9)
        val compact = solver.solve(d, DisplayProfiles.COMPACT)
        assertEquals(compact.pane(id("a"))!!.boundsDp.x, compact.pane(id("b"))!!.boundsDp.x, 1e-9)
        assertTrue(compact.pane(id("b"))!!.boundsDp.y > compact.pane(id("a"))!!.boundsDp.y)
        // Without a compact arrangement the wide one serves compact displays too.
        val shared = solver.solve(d.copy(layout = d.layout.copy(compact = null)), DisplayProfiles.COMPACT)
        assertEquals(shared.pane(id("a"))!!.boundsDp.y, shared.pane(id("b"))!!.boundsDp.y, 1e-9)
    }

    @Test
    fun aFullScreenPaneFillsTheContentAndTheOthersAreHiddenNotClosed() {
        val d = rowDoc(tile("clock"), tile("trip"), tile("media")).copy(fullscreen = id("b"))
        val solved = solver.solve(d, DisplayProfiles.WIDE_CAR)
        assertEquals(listOf(id("b")), solved.panes.map { it.id })
        assertEquals(solved.contentDp, solved.panes.single().boundsDp)
        assertEquals(listOf(id("a"), id("c")), solved.hidden)
        assertTrue(solved.dividers.isEmpty())
    }

    @Test
    fun hitTestingFindsRailItemsDividersAndPanesIncludingTheirCorners() {
        val d = rowDoc(
            tile("clock"),
            tile("trip")
        ).copy(rail = RailConfig(shortcuts = listOf(Shortcut("org.example.maps"))))
        val solved = solver.solve(d, DisplayProfiles.WIDE_CAR)
        // Host status, one centered pin, and two trailing commands on a 720 px rail with seven slots.
        assertEquals(HitTarget.RailBackground, solved.hitTest(10, 10))
        val maps = HitTarget.Rail(RailItem.App(Shortcut("org.example.maps")))
        assertEquals(HitTarget.RailBackground, solved.hitTest(10, 256))
        assertEquals(maps, solved.hitTest(10, 257))
        assertEquals(maps, solved.hitTest(143, 359))
        assertEquals(HitTarget.RailBackground, solved.hitTest(10, 360))
        assertEquals(HitTarget.Rail(RailItem.Back), solved.hitTest(10, 514))
        assertEquals(HitTarget.Rail(RailItem.Back), solved.hitTest(143, 616))
        assertEquals(HitTarget.Rail(RailItem.Home), solved.hitTest(10, 617))
        assertEquals(HitTarget.Rail(RailItem.Home), solved.hitTest(143, 719))
        val divider = solved.dividers.single()
        assertEquals(HitTarget.Divider(divider.ref), solved.hitTest(divider.boundsPx.left, 0))
        assertEquals(HitTarget.Divider(divider.ref), solved.hitTest(divider.boundsPx.right - 1, 719))
        for (slot in solved.panes) {
            val r = slot.boundsPx
            for ((x, y) in listOf(
                r.left to r.top,
                r.right - 1 to r.top,
                r.left to r.bottom - 1,
                r.right - 1 to r.bottom - 1
            )) {
                assertEquals(slot.id, (solved.hitTest(x, y) as HitTarget.Pane).id)
            }
        }
        assertEquals(HitTarget.Outside, solved.hitTest(1744, 10))
        assertEquals(HitTarget.Outside, solved.hitTest(500, -1))
    }
}
