// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutNodeTest {
    @Test
    fun removingAPaneCollapsesASplitLeftWithOneChild() {
        val tree = row(leaf("a"), column(leaf("b"), leaf("c"), weight = 2.0))
        assertEquals(row(leaf("a"), leaf("c", 2.0)), tree.without(id("b")))
        assertNull(leaf("a").without(id("a")))
    }

    @Test
    fun aPaneBesideASiblingOnTheSameAxisSplitsOnlyThatSiblingsShare() {
        val tree = row(leaf("a", 2.0), leaf("b"))
        val added = tree.withPaneBeside(id("a"), id("n"), Side.END) as LayoutNode.Split
        assertEquals(listOf(id("a"), id("n"), id("b")), added.leaves())
        assertEquals(listOf(1.0, 1.0, 1.0), added.children.map { it.weight })
    }

    @Test
    fun aPaneAcrossTheAxisWrapsTheTargetInANewSplit() {
        val tree = row(leaf("a"), leaf("b"))
        val added = tree.withPaneBeside(id("b"), id("n"), Side.TOP)
        assertEquals(row(leaf("a"), column(leaf("n", 0.5), leaf("b", 0.5))), added)
        assertEquals(2, added.depth())
    }

    @Test
    fun aPaneBesideTheWholeScreenTakesItsShareOfIt() {
        val added =
            row(leaf("a"), leaf("b")).withPaneBeside(null, id("n"), Side.START, share = 1.0 / 3) as LayoutNode.Split
        assertEquals(listOf(id("n"), id("a"), id("b")), added.leaves())
        assertEquals(1.0, added.children[0].weight, 1e-9)
    }

    @Test
    fun swappingExchangesPanesAndKeepsEachPositionsWeight() {
        val tree = row(leaf("a", 3.0), column(leaf("b"), leaf("c")))
        assertEquals(row(leaf("c", 3.0), column(leaf("b"), leaf("a"))), tree.swapped(id("a"), id("c")))
    }

    @Test
    fun aShownPathLeadsToTheSameSplitInTheWholeTree() {
        // Without h the first column collapses into its row, so the shown tree is one level shallower there.
        val tree = row(column(leaf("h"), row(leaf("a"), leaf("b"))), leaf("c"))
        assertEquals(row(row(leaf("a"), leaf("b")), leaf("c")), tree.without(id("h")))
        assertEquals(ShownSplit(emptyList(), listOf(0, 1)), tree.shownSplit(listOf(id("h")), emptyList()))
        assertEquals(ShownSplit(listOf(0, 1), listOf(0, 1)), tree.shownSplit(listOf(id("h")), listOf(0)))
        assertNull(tree.shownSplit(listOf(id("h")), listOf(1)))
        assertNull(tree.shownSplit(listOf(id("h")), listOf(5)))
        assertEquals(ShownSplit(listOf(0), listOf(0, 1)), tree.shownSplit(emptyList(), listOf(0)))
    }

    @Test
    fun aSplitWithEveryWindowHiddenIsNotThere() {
        val tree = row(leaf("a"), column(leaf("h"), leaf("i")), column(leaf("b"), leaf("j"), leaf("c")))
        val hidden = listOf(id("h"), id("i"), id("j"))
        val shown = hidden.fold(tree as LayoutNode) { t, pane -> t.without(pane)!! }
        assertEquals(row(leaf("a"), column(leaf("b"), leaf("c"))), shown)
        assertEquals(ShownSplit(emptyList(), listOf(0, 2)), tree.shownSplit(hidden, emptyList()))
        assertEquals(ShownSplit(listOf(2), listOf(0, 2)), tree.shownSplit(hidden, listOf(1)))
    }

    @Test
    fun reweightingShownWindowsLeavesAHiddenSiblingItsShare() {
        val tree = row(leaf("a", 1.0), leaf("h", 2.0), leaf("b", 3.0))
        val changed = tree.reweighted(listOf(id("h")), emptyList(), listOf(300.0, 100.0))
        assertEquals(row(leaf("a", 3.0), leaf("h", 2.0), leaf("b", 1.0)), changed)
        assertEquals(row(leaf("a", 5.0), leaf("b", 7.0)), row(leaf("a"), leaf("b")).reweighted(emptyList(), emptyList(), listOf(5.0, 7.0)))
    }

    @Test
    fun everyWayToDockPutsThePaneAlongTheWholeEdgeAndKeepsTheOthers() {
        val trees = listOf(
            row(leaf("a"), leaf("b", 2.0)),
            row(leaf("a"), leaf("b"), leaf("c")),
            row(leaf("a", 2.0), column(leaf("b"), leaf("c"))),
            column(row(leaf("a"), leaf("b")), leaf("c")),
            row(column(leaf("a"), leaf("b")), column(leaf("c"), leaf("d"))),
            row(leaf("a"), column(leaf("b"), row(leaf("c"), leaf("d")))),
        )
        for (tree in trees) for (pane in tree.leaves()) for (edge in Side.entries) {
            for (docked in tree.dockings(pane, edge)) {
                val what = "$pane at $edge of $tree: $docked"
                assertTrue(what, docked.spans(pane, edge))
                assertEquals(what, tree.leaves().toSet(), docked.leaves().toSet())
                assertEquals(what, tree.leaves().size, docked.leaves().size)
                assertTrue(what, docked.depth() <= ScreenLimits.MAX_DEPTH)
                // Still true of what is shown when any other window is minimized.
                for (hidden in tree.leaves() - pane) {
                    val shown = docked.without(hidden)!!
                    if (shown.leaves().size > 1) assertTrue("$what without $hidden", shown.spans(pane, edge))
                }
            }
        }
    }

    @Test
    fun ofTwoWindowsTheDockedOneNeverGetsTheSmallerSlot() {
        val tree = row(leaf("a", 1.0), leaf("b", 2.0))
        assertEquals(row(leaf("b", 2.0), leaf("a", 1.0)), tree.dockings(id("b"), Side.START).first())
        assertEquals(row(leaf("b", 1.0), leaf("a", 2.0)), tree.dockings(id("a"), Side.END).first())
    }

    @Test
    fun pathsLeadToPanes() {
        val tree = row(leaf("a"), column(leaf("b"), leaf("c")))
        assertEquals(listOf(1, 1), tree.pathOf(id("c")))
        assertEquals(leaf("c"), tree.nodeAt(listOf(1, 1)))
        assertNull(tree.pathOf(id("z")))
        assertNull(tree.nodeAt(listOf(0, 0)))
    }
}
