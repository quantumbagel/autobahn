// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.SizeClass
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.LoadReport
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TestTiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Personalization acceptance row as a repeatable fixture: shrink the trip pane and save it as a named screen by
 * voice, reproduce it by touch, restart offline, switch display sizes, Undo, and recover from an app that is missing.
 */
class PersonalizationFlowTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private var profile: DisplayProfile = DisplayProfiles.WIDE_CAR
    private var drive = DriveState.PARKED_VERIFIED
    private val start = rowDoc(tile("clock"), tile("trip"), tile("media"))
    private var n = 0

    private fun editor(dir: String): ScreenEditor = ScreenEditor(
        store = FileScreenStore.open(folder.root.toPath().resolve(dir), clock, TestTiles.registry()) { start },
        registry = TestTiles.registry(),
        clock = clock,
        activeProfile = { profile },
        driving = ParkGate { drive },
        capability = CapabilityCheck.ANY,
    )

    private fun ScreenEditor.run(op: EditOp, source: EditSource): EditResult =
        submit(EditRequest("r${++n}", source, live.revision, op))

    /** "Make the trip smaller": the divider before the trip pane moves towards it. Both sources send the same op. */
    private fun shrinkTrip(e: ScreenEditor, source: EditSource) =
        e.run(EditOp.ResizeDivider(DividerRef(emptyList(), 0), 80.0), source)

    @Test
    fun voiceAndTouchMakeTheSameScreenWhichSurvivesARestartAndBothDisplaySizes() {
        val voice = editor("voice")
        assertTrue(shrinkTrip(voice, EditSource.VOICE) is EditResult.Committed)
        assertTrue(voice.run(EditOp.SaveAs("Weekend"), EditSource.VOICE) is EditResult.Committed)

        val touch = editor("touch")
        assertTrue(shrinkTrip(touch, EditSource.TOUCH) is EditResult.Committed)
        assertTrue(touch.run(EditOp.SaveAs("Weekend"), EditSource.TOUCH) is EditResult.Committed)
        assertEquals(voice.live.layout, touch.live.layout)

        val trip = LayoutSolver().solve(voice.live, profile).pane(id("b"))!!.boundsDp.width
        assertEquals(LayoutSolver().solve(start, profile).pane(id("b"))!!.boundsDp.width - 80.0, trip, 0.01)

        // Restart with no network and no in-memory state.
        val restarted = editor("voice")
        assertEquals(voice.live, restarted.live)
        assertEquals(listOf("Weekend"), restarted.namedScreens)

        // The compact car cannot fit three side by side at these sizes; the problems say which panes.
        profile = DisplayProfiles.COMPACT
        val compactProblems = restarted.liveProblems()
        assertEquals(
            setOf(id("b"), id("c")),
            compactProblems.filter { it.code == ProblemCode.TOO_SMALL }.map { it.pane }.toSet()
        )

        // Give compact displays their own arrangement and save the screen again.
        assertTrue(
            restarted.run(
                EditOp.SetArrangement(SizeClass.COMPACT, column(leaf("a"), row(leaf("b"), leaf("c")))),
                EditSource.TOUCH
            ) is EditResult.Committed
        )
        assertTrue(restarted.run(EditOp.SaveAs("Weekend"), EditSource.TOUCH) is EditResult.Committed)
        assertEquals(emptyList<Any>(), restarted.liveProblems())
        profile = DisplayProfiles.WIDE_CAR
        assertEquals(emptyList<Any>(), restarted.liveProblems())
        assertEquals(trip, LayoutSolver().solve(restarted.live, profile).pane(id("b"))!!.boundsDp.width, 0.01)

        // Undo steps back through the save and the arrangement.
        assertTrue(restarted.run(EditOp.Undo, EditSource.VOICE) is EditResult.Committed)
        assertTrue(restarted.run(EditOp.Undo, EditSource.VOICE) is EditResult.Committed)
        assertNull(restarted.live.layout.compact)
    }

    @Test
    fun aMissingAppIsNamedAndRestoreBringsBackTheScreenBeforeIt() {
        val e = editor("missing")
        val before = e.live
        val put = e.run(
            EditOp.ReplaceContent(id("c"), app("org.example.music", HostingMode.SYSTEM_SPLIT, "Music")),
            EditSource.VOICE
        ) as EditResult.Committed
        val failed = e.report(
            put.requestId,
            id("c"),
            PaneObservation.Failed("Music is not installed on this phone.")
        ) as EditOutcome.PaneFailed
        assertEquals(id("c"), failed.failures.single().pane)
        val restore = requireNotNull(e.restoreRequest(put.requestId, "restore", EditSource.TOUCH))
        assertTrue(e.submit(restore) is EditResult.Committed)
        assertTrue(e.live.sameContentAs(before))
        assertTrue(editor("missing").live.sameContentAs(before))
    }

    @Test
    fun voiceIsHeldToTheSameDrivingRulesAsTouch() {
        val e = editor("driving")
        drive = DriveState.MOVING
        val byVoice = shrinkTrip(e, EditSource.VOICE) as EditResult.Rejected
        val byTouch = shrinkTrip(e, EditSource.TOUCH) as EditResult.Rejected
        assertEquals(Stage.DRIVING, byVoice.stage)
        assertEquals(byVoice.reason, byTouch.reason)
    }

    @Test
    fun aCleanOpenIsReported() {
        val store = FileScreenStore.open(folder.root.toPath().resolve("fresh"), clock) { start }
        assertEquals(LoadReport.Fresh, store.loadReport)
    }
}
