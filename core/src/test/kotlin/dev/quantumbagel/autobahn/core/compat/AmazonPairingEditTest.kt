// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.compat

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.edit.DriveState
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.edit.ParkGate
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Amazon Music's preferred width beside a companion, through the edit pipeline: it applies wherever the app's pane
 * ends up in a row at the triggering size, not only when a pane is added directly beside a lone app. The preference is
 * read in one place, `LayoutSolver.pairedWeights`.
 */
class AmazonPairingEditTest {
    private val amazon = app("com.amazon.mp3", HostingMode.SYSTEM_SPLIT, "Amazon Music")
    private val solver = LayoutSolver(CompatProfiles.builtIn())

    private fun editorFor(start: ScreenDocument, profile: DisplayProfile = DisplayProfiles.WIDE_CAR): ScreenEditor {
        val clock = FakeClock()
        return ScreenEditor(
            store = InMemoryScreenStore(start, clock),
            registry = TileRegistry.builtIn(),
            clock = clock,
            activeProfile = { profile },
            driving = ParkGate { DriveState.PARKED_VERIFIED },
        )
    }

    private var n = 0
    private fun ScreenEditor.add(op: EditOp.AddPane) {
        val r = submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op))
        assertTrue("$r", r is EditResult.Committed)
    }

    private fun ScreenEditor.widthOf(pane: String, profile: DisplayProfile = DisplayProfiles.WIDE_CAR): Double =
        solver.solve(live, profile).pane(id(pane))!!.boundsDp.width

    @Test
    fun theOldCaseStillWorks_aCompanionBesideALoneApp() {
        val editor = editorFor(doc(listOf(pane("a", amazon)), leaf("a")))
        editor.add(EditOp.AddPane(tile("clock")))
        assertEquals(374.4, editor.widthOf("a"), 0.01)
    }

    @Test
    fun theAppAlreadyInARowKeepsItsPreferredWidthWhenAnotherPaneJoinsTheRow() {
        val editor = editorFor(doc(listOf(pane("a", amazon), pane("b", tile("clock"))), row(leaf("a"), leaf("b"))))
        editor.add(EditOp.AddPane(tile("vehicle"), beside = id("b"), side = Side.END))
        assertEquals(374.4, editor.widthOf("a"), 0.01)
        // The companions share the rest in their (equal) proportions.
        assertEquals(editor.widthOf("b"), editor.widthOf("p1"), 0.01)
    }

    @Test
    fun aPaneAddedBesideTheAppInsideItsRowAlsoPairs() {
        val editor = editorFor(doc(listOf(pane("a", amazon), pane("b", tile("clock"))), row(leaf("a"), leaf("b"))))
        editor.add(EditOp.AddPane(tile("vehicle"), beside = id("a"), side = Side.START))
        assertEquals(374.4, editor.widthOf("a"), 0.01)
    }

    @Test
    fun anAppInANestedRowIsPairedToo() {
        val panes = listOf(pane("a", amazon), pane("b", tile("clock")), pane("c", tile("trip")))
        // A tablet is tall enough for the inner row to want Amazon's width; on the 480 dp car it would not be.
        val tablet = DisplayProfiles.TABLET
        val editor = editorFor(doc(panes, column(row(leaf("a"), leaf("b"), weight = 3.0), leaf("c"))), tablet)
        editor.add(EditOp.AddPane(tile("vehicle"), beside = id("b"), side = Side.END))
        val slot = solver.solve(editor.live, tablet).pane(id("a"))!!
        assertEquals(minOf(560.0, slot.boundsDp.height * 0.78), slot.boundsDp.width, 0.01)
        assertTrue(slot.boundsDp.width > 400.0)
    }

    @Test
    fun itDoesNothingWhereTheCompanionWouldNotFit() {
        val editor = editorFor(
            doc(listOf(pane("a", amazon), pane("b", tile("clock"))), row(leaf("a"), leaf("b"))),
            DisplayProfiles.COMPACT,
        )
        editor.add(EditOp.AddPane(tile("vehicle"), beside = id("b"), side = Side.END))
        val a = editor.widthOf("a", DisplayProfiles.COMPACT)
        // 688 dp is too narrow for 374 plus a 352 companion: Amazon keeps the half it had, the clock's half is split.
        assertEquals(336.0, a, 0.01)
        assertEquals(168.0, editor.widthOf("b", DisplayProfiles.COMPACT), 0.01)
        assertEquals(168.0, editor.widthOf("p1", DisplayProfiles.COMPACT), 0.01)
    }

    @Test
    fun aShortcutIsNotAnAppPlayerAndKeepsItsShare() {
        val shortcut = app("com.amazon.mp3", HostingMode.SHORTCUT, "Amazon Music")
        val editor = editorFor(doc(listOf(pane("a", shortcut)), leaf("a")))
        editor.add(EditOp.AddPane(tile("clock")))
        assertEquals(editor.widthOf("a"), editor.widthOf("p1"), 0.01)
    }

    @Test
    fun theSolverIsTheOnePlaceThatKnowsThePreference() {
        val start = doc(listOf(pane("a", amazon), pane("b", tile("clock"))), row(leaf("a"), leaf("b")))
        val weights = solver.pairedWeights(start, DisplayProfiles.WIDE_CAR, emptyList())!!
        // 1050.7 dp wide, 8 dp gap: Amazon 374.4, the clock the rest.
        assertEquals(374.4, weights[0], 0.001)
        assertEquals(1050.67 - 8.0 - 374.4, weights[1], 0.05)
        assertEquals(null, solver.pairedWeights(start, DisplayProfiles.WIDE_CAR, listOf(0)))
        assertEquals(null, LayoutSolver().pairedWeights(start, DisplayProfiles.WIDE_CAR, emptyList()))
    }
}
