// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.screen.nodeAt
import dev.quantumbagel.autobahn.core.store.FileScreenStore
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Docking, minimizing and restoring windows, and balancing a divider, through the whole edit pipeline. */
class ArrangeWindowsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeClock()
    private val registry = TileRegistry.builtIn()
    private val solver = LayoutSolver()
    private var profile: DisplayProfile = DisplayProfiles.WIDE_CAR
    private var fitProfiles: List<DisplayProfile> = listOf(DisplayProfiles.WIDE_CAR)
    private var drive = DriveState.PARKED_VERIFIED
    private var n = 0

    /** The arrangement of the design study: a main window beside two stacked ones. */
    private val study = doc(
        listOf(pane("main", tile("clock")), pane("upper", tile("trip")), pane("lower", tile("vehicle"))),
        row(leaf("main", 62.0), column(leaf("upper", 58.0), leaf("lower", 42.0), weight = 38.0)),
    )

    private fun editor(store: ScreenStore) = ScreenEditor(
        store = store,
        registry = registry,
        clock = clock,
        activeProfile = { profile },
        driving = ParkGate { drive },
        capability = { CapabilityVerdict.Supported },
        fitProfiles = { fitProfiles },
    )

    private fun editor(start: ScreenDocument = study) = editor(InMemoryScreenStore(start, clock))

    private fun ScreenEditor.run(op: EditOp, temporary: Boolean = false): EditResult =
        submit(EditRequest("r${++n}", EditSource.TOUCH, live.revision, op, temporary))

    private fun EditResult.committed(): EditResult.Committed =
        this as? EditResult.Committed ?: throw AssertionError("expected a commit, got $this")

    private fun EditResult.rejected(stage: Stage): EditResult.Rejected {
        val r = this as? EditResult.Rejected ?: throw AssertionError("expected a rejection at $stage, got $this")
        assertEquals(r.reason, stage, r.stage)
        return r
    }

    private fun ScreenEditor.bounds(pane: String, on: DisplayProfile = profile): RectDp =
        solver.solve(live, on).pane(id(pane))!!.boundsDp

    // ---------------------------------------------------------------- dock

    @Test
    fun dockingTradesPlacesWithTheMainWindowSoTheSlotsKeepTheirSizes() {
        val editor = editor()
        editor.run(EditOp.DockPane(id("upper"), Side.START)).committed()
        assertEquals(
            row(leaf("upper", 62.0), column(leaf("main", 58.0), leaf("lower", 42.0), weight = 38.0)),
            editor.live.layout.wide,
        )
        assertEquals("the same windows with the same content", study.layout.panes, editor.live.layout.panes)
        assertEquals(editor.live, editor.saved)

        // One step back is exactly the arrangement before.
        editor.run(EditOp.Undo).committed()
        assertTrue(editor.live.sameContentAs(study))
    }

    @Test
    fun dockingAtTheOtherEdgeMirrorsTheArrangementAndTakesTheMainSlotAlong() {
        val editor = editor()
        editor.run(EditOp.DockPane(id("lower"), Side.END)).committed()
        assertEquals(
            row(column(leaf("upper", 58.0), leaf("main", 42.0), weight = 38.0), leaf("lower", 62.0)),
            editor.live.layout.wide,
        )
        val content = solver.solve(editor.live, profile).contentDp
        assertEquals(content.right, editor.bounds("lower").right, 0.01)
        assertEquals(content.height, editor.bounds("lower").height, 0.01)
    }

    @Test
    fun dockingTheMainWindowAtTheOtherEdgeKeepsItsSize() {
        val editor = editor()
        val before = editor.bounds("main").width
        editor.run(EditOp.DockPane(id("main"), Side.END)).committed()
        assertEquals(before, editor.bounds("main").width, 0.01)
        assertEquals(listOf(id("upper"), id("lower"), id("main")), editor.live.layout.wide.leaves())
    }

    @Test
    fun aStackedWindowDocksAtTheTopAndBottomInPortrait() {
        profile = DisplayProfiles.PORTRAIT_PHONE
        fitProfiles = listOf(profile)
        val editor = editor(study.copy(layout = study.layout.copy(portrait = column(leaf("main"), leaf("upper"), leaf("lower")))))
        editor.run(EditOp.DockPane(id("lower"), Side.TOP)).committed()
        assertEquals(listOf(id("lower"), id("upper"), id("main")), editor.live.layout.portrait!!.leaves())
        editor.run(EditOp.DockPane(id("upper"), Side.BOTTOM)).committed()
        assertEquals(listOf(id("lower"), id("main"), id("upper")), editor.live.layout.portrait!!.leaves())
        assertEquals("the wide arrangement is another display's", study.layout.wide, editor.live.layout.wide)
    }

    @Test
    fun withNoWindowAlongThatEdgeTheDockedOneTakesHalfAndTheOthersStack() {
        val editor = editor(study.copy(layout = study.layout.copy(wide = column(row(leaf("main"), leaf("upper")), leaf("lower")))))
        editor.run(EditOp.DockPane(id("lower"), Side.START)).committed()
        assertEquals(editor.bounds("main").width, editor.bounds("lower").width, 0.01)
        assertEquals(solver.solve(editor.live, profile).contentDp.height, editor.bounds("lower").height, 0.01)
        assertTrue("the others are stacked", editor.bounds("main").bottom < editor.bounds("upper").y)
    }

    @Test
    fun whenTheOtherWindowDoesNotFitTheFreedSlotDockingFindsRoomInsteadOfRefusing() {
        // Maps needs 280 x 200 dp; the lower slot is 198 dp tall.
        val editor = editor(study.copy(layout = study.layout.withContent(id("main"), app("org.example.maps"))))
        editor.run(EditOp.DockPane(id("lower"), Side.END)).committed()
        assertTrue(editor.bounds("main").height >= 200.0)
        assertEquals(solver.solve(editor.live, profile).contentDp.right, editor.bounds("lower").right, 0.01)
        assertEquals(emptyList<Any>(), editor.liveProblems())
    }

    @Test
    fun aDockThatFitsNowhereIsRefusedByTheFitStageAndChangesNothing() {
        fitProfiles = listOf(DisplayProfiles.COMPACT)
        profile = DisplayProfiles.COMPACT
        val stacked = column(row(leaf("a"), leaf("b")), row(leaf("c"), leaf("d")))
        val apps = listOf("a", "b", "c", "d").map { pane(it, app("org.example.$it")) }
        val editor = editor(doc(apps, stacked))
        val before = editor.live
        editor.run(EditOp.DockPane(id("a"), Side.START)).rejected(Stage.FIT)
        assertEquals(before, editor.live)
    }

    @Test
    fun dockingSaysWhyWhenThereIsNothingToDo() {
        val editor = editor()
        assertTrue(
            editor.run(EditOp.DockPane(id("main"), Side.START)).rejected(Stage.REQUEST).reason.contains("already at that edge")
        )
        editor.run(EditOp.DockPane(id("nobody"), Side.START)).rejected(Stage.REQUEST)
        editor(rowDoc(tile("clock"))).run(EditOp.DockPane(id("a"), Side.START)).rejected(Stage.REQUEST)
    }

    // ---------------------------------------------------------------- minimize and restore

    @Test
    fun aMinimizedWindowLeavesTheScreenButNotTheLayoutAndComesBackExactly() {
        val editor = editor(study.copy(layout = study.layout.copy(compact = column(leaf("upper"), leaf("main"), leaf("lower")))))
        val before = editor.live
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        for (display in listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)) {
            assertEquals(setOf(id("main"), id("lower")), solver.solve(editor.live, display).panes.map { it.id }.toSet())
        }
        assertEquals("the lower window has the whole column", 480.0, editor.bounds("lower").height, 0.01)
        assertEquals(before.layout, editor.live.layout.restored())

        editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertTrue(editor.live.sameContentAs(before))
    }

    @Test
    fun minimizingAndRestoringAreOneUndoStepEach() {
        val editor = editor()
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        val minimized = editor.live
        editor.run(EditOp.RestorePane(id("upper"))).committed()
        editor.run(EditOp.Undo).committed()
        assertTrue(editor.live.sameContentAs(minimized))
        editor.run(EditOp.Undo).committed()
        assertTrue(editor.live.sameContentAs(study))
    }

    @Test
    fun aMinimizedWindowSurvivesProcessDeathAndASavedScreen() {
        val dir = folder.root.toPath().resolve("Autobahn")
        val first = editor(FileScreenStore.open(dir, clock) { study })
        first.run(EditOp.MinimizePane(id("upper"))).committed()
        first.run(EditOp.SaveAs("Quiet")).committed()

        val second = editor(FileScreenStore.open(dir, clock) { study })
        assertEquals(id("upper"), second.live.layout.minimized)
        second.run(EditOp.Reset).committed()
        second.run(EditOp.SwitchTo("Quiet")).committed()
        second.run(EditOp.RestorePane(id("upper"))).committed()
        assertEquals(study.layout, second.live.layout)
    }

    @Test
    fun severalWindowsAndNeverTheLastOneShown() {
        val editor = editor()
        editor.run(EditOp.RestorePane(id("upper"))).rejected(Stage.REQUEST)
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        editor.run(EditOp.MinimizePane(id("upper"))).rejected(Stage.REQUEST)
        editor.run(EditOp.RestorePane(id("main"))).rejected(Stage.REQUEST)
        editor.run(EditOp.MinimizePane(id("main"))).committed()
        assertEquals(listOf(id("main"), id("upper")), editor.live.layout.minimizedPanes)
        val last = editor.live.layout.shownPanes.single().id
        assertEquals("That's the only window here.", editor.run(EditOp.MinimizePane(last)).rejected(Stage.REQUEST).reason)

        // Each comes back alone, to its place, and the other stays away.
        editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertEquals(listOf(id("main")), editor.live.layout.minimizedPanes)
        editor.run(EditOp.ClosePane(id("main"))).committed()
        assertEquals(emptyList<Any>(), editor.live.layout.minimizedPanes)
        editor.run(EditOp.Undo).committed()
        editor.run(EditOp.RestorePane(id("main"))).committed()
        assertEquals(study.layout, editor.live.layout)
        editor(rowDoc(tile("clock"))).run(EditOp.MinimizePane(id("a"))).rejected(Stage.REQUEST)
    }

    @Test
    fun editsThatNeedToSeeTheWindowAskForItBackFirst() {
        val editor = editor()
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        val refused = listOf(
            EditOp.SwapPanes(id("main"), id("upper")),
            EditOp.DockPane(id("upper"), Side.START),
            EditOp.MovePane(id("upper"), id("main"), Side.END),
            EditOp.MovePane(id("main"), id("upper"), Side.END),
            EditOp.ReplaceContent(id("upper"), tile("counter")),
            EditOp.AddPane(tile("counter"), beside = id("upper")),
        )
        for (op in refused) {
            assertEquals("That window is minimized. Restore it first.", editor.run(op).rejected(Stage.REQUEST).reason)
        }
    }

    @Test
    fun closingAroundAMinimizedWindowLosesNothingElse() {
        val editor = editor()
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        editor.run(EditOp.ClosePane(id("main"))).committed()
        // The last window shown is emptied, as the last window always is; the minimized one stays as it was.
        editor.run(EditOp.ClosePane(id("lower"))).committed()
        assertEquals(PaneContent.Empty, editor.live.layout.content(id("lower")))
        assertEquals(id("upper"), editor.live.layout.minimized)
        assertEquals(tile("trip"), editor.live.layout.content(id("upper")))

        editor.run(EditOp.ClosePane(id("upper"))).committed()
        assertNull(editor.live.layout.minimized)
        assertEquals(listOf(id("lower")), editor.live.layout.ids)
    }

    @Test
    fun fullScreenAndMinimizedNeverMeanTheSameWindow() {
        val editor = editor()
        editor.run(EditOp.Fullscreen(id("upper"))).committed()
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        assertNull(editor.live.fullscreen)

        // Restoring shows the window even when another one is full screen.
        editor.run(EditOp.Fullscreen(id("main"))).committed()
        editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertNull(editor.live.fullscreen)

        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        editor.run(EditOp.Fullscreen(id("upper"))).committed()
        assertNull(editor.live.layout.minimized)
        assertEquals(id("upper"), editor.live.fullscreen)
    }

    @Test
    fun arrangingTheOthersKeepsTheMinimizedWindowsPlace() {
        val editor = editor()
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        editor.run(EditOp.SwapPanes(id("main"), id("lower"))).committed()
        editor.run(EditOp.DockPane(id("lower"), Side.END)).committed()
        editor.run(EditOp.AddPane(tile("counter"), beside = id("lower"), side = Side.TOP)).committed()
        editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertEquals(setOf(id("main"), id("upper"), id("lower"), id("p1")), editor.live.layout.wide.leaves().toSet())
        assertEquals("still above the window it was above", listOf(id("upper"), id("main")), editor.live.layout.wide.leaves().take(2))
    }

    @Test
    fun aDividerNextToAMinimizedWindowLeavesThatWindowItsShare() {
        val editor = editor(rowDoc(tile("clock"), tile("trip"), tile("vehicle")))
        val width = editor.bounds("b").width
        editor.run(EditOp.MinimizePane(id("b"))).committed()
        editor.run(EditOp.ResizeDivider(DividerRef(emptyList(), 0), 100.0)).committed()
        editor.run(EditOp.SetWeights(emptyList(), listOf(300.0, 100.0))).committed()
        editor.run(EditOp.RestorePane(id("b"))).committed()
        assertEquals(width, editor.bounds("b").width, 0.01)
        assertEquals(3.0, editor.bounds("a").width / editor.bounds("c").width, 0.01)
    }

    /** Whatever is done meanwhile, the window can come back: that is judged when the edit is made, not when it is asked for. */
    @Test
    fun noEditMadeMeanwhileCanStrandTheMinimizedWindow() {
        val tiles = listOf("clock", "trip", "media", "places", "vehicle", "counter")
        var refused = 0
        for (seed in 1..60) {
            val random = Random(seed)
            fitProfiles = listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)
            profile = fitProfiles.random(random)
            val editor = editor()
            val hidden = editor.live.layout.ids.random(random)
            editor.run(EditOp.MinimizePane(hidden)).committed()
            repeat(25) {
                val shown = editor.live.layout.shownPanes.map { it.id }
                val divider = solver.solve(editor.live, profile).dividers.random(random).ref
                val op = when (random.nextInt(6)) {
                    0 -> EditOp.ResizeDivider(divider, random.nextDouble(-900.0, 900.0))
                    1 -> EditOp.BalanceDivider(divider)
                    2 -> EditOp.SwapPanes(shown[0], shown[1])
                    3 -> EditOp.DockPane(shown.random(random), Side.entries.random(random))
                    4 -> EditOp.MovePane(shown[0], shown[1], Side.entries.random(random))
                    else -> EditOp.ReplaceContent(shown.random(random), tile(tiles.random(random)))
                }
                if (editor.run(op) is EditResult.Rejected) refused++
                assertEquals("seed $seed", hidden, editor.live.layout.minimized)
            }
            editor.run(EditOp.RestorePane(hidden)).committed()
            assertEquals("seed $seed", emptyList<Any>(), editor.liveProblems())
        }
        assertTrue("some edits were refused, or this proves nothing", refused > 0)
    }

    @Test
    fun aDragBesideAMinimizedWindowStopsWhereThatWindowWouldStillFit() {
        // Media needs 240 dp beside the main window; the vehicle tile that is left there needs only 160.
        val editor = editor(study.copy(layout = study.layout.withContent(id("upper"), tile("media"))))
        editor.run(EditOp.MinimizePane(id("upper"))).committed()
        editor.run(EditOp.ResizeDivider(DividerRef(emptyList(), 0), 5_000.0)).committed()
        assertEquals(240.0, editor.bounds("lower").width, 0.01)
        editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertEquals(240.0, editor.bounds("upper").width, 0.01)
    }

    @Test
    fun aWindowMinimizedOnALargeDisplayCanBeRestoredAfterASmallerOneConnects() {
        val wide = doc(
            listOf(pane("a", tile("places")), pane("b", tile("places")), pane("c", tile("places"))),
            row(leaf("a"), leaf("b"), leaf("c")),
        )
        val editor = editor(wide)
        editor.run(EditOp.MinimizePane(id("b"))).committed()
        fitProfiles = listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)
        editor.run(EditOp.RestorePane(id("b"))).committed()
        assertTrue("the screen says what is cramped, as after any smaller display", editor.liveProblems().isNotEmpty())
    }

    // ---------------------------------------------------------------- driving and what the host must show

    @Test
    fun arrangingNeedsParkAndUndoCannotBringAnAppBackWhileMoving() {
        val music = study.copy(layout = study.layout.withContent(id("upper"), app("org.example.music", label = "Music")))
        val editor = editor(music)
        val ops = listOf(
            EditOp.DockPane(id("upper"), Side.START),
            EditOp.MinimizePane(id("upper")),
            EditOp.BalanceDivider(DividerRef(emptyList(), 0)),
        )
        for (state in listOf(DriveState.MOVING, DriveState.UNKNOWN)) {
            drive = state
            for (op in ops) editor.run(op).rejected(Stage.DRIVING)
        }
        drive = DriveState.PARKED_VERIFIED
        editor.run(EditOp.MinimizePane(id("upper"))).committed()

        drive = DriveState.MOVING
        editor.run(EditOp.RestorePane(id("upper"))).rejected(Stage.DRIVING)
        editor.run(EditOp.Fullscreen(id("upper"))).rejected(Stage.DRIVING)
        assertEquals("Park to open apps in a window.", editor.run(EditOp.Undo).rejected(Stage.DRIVING).reason)
        editor.run(EditOp.Fullscreen(id("main"))).committed()
    }

    @Test
    fun aMinimizedWindowIsNotAwaitedAndARestoredOneIs() {
        val editor = editor()
        val added = editor.run(EditOp.ReplaceContent(id("upper"), app("org.example.music"))).committed()
        assertEquals(EditOutcome.Pending(added.requestId, setOf(id("upper"))), editor.outcome(added.requestId))

        val minimized = editor.run(EditOp.MinimizePane(id("upper"))).committed()
        assertEquals(EditOutcome.AllAppeared(added.requestId, emptySet()), editor.outcome(added.requestId))
        assertEquals(EditOutcome.AllAppeared(minimized.requestId, emptySet()), editor.outcome(minimized.requestId))

        val restored = editor.run(EditOp.RestorePane(id("upper"))).committed()
        assertEquals(setOf(id("upper")), restored.affectedPanes)
        assertEquals(EditOutcome.Pending(restored.requestId, setOf(id("upper"))), editor.outcome(restored.requestId))
    }

    @Test
    fun arrangingOnAnOldRevisionIsRefused() {
        val editor = editor()
        val old = editor.live.revision
        editor.run(EditOp.SwapPanes(id("main"), id("upper"))).committed()
        for (op in listOf(EditOp.DockPane(id("lower"), Side.START), EditOp.MinimizePane(id("lower")))) {
            editor.submit(EditRequest("r${++n}", EditSource.TOUCH, old, op)).rejected(Stage.REVISION)
        }
    }

    // ---------------------------------------------------------------- dividers

    @Test
    fun balancingMakesTheTwoSidesEqualInOneStep() {
        val editor = editor()
        val divider = DividerRef(listOf(1), 0)
        editor.run(EditOp.BalanceDivider(divider)).committed()
        assertEquals(editor.bounds("upper").height, editor.bounds("lower").height, 0.01)
        assertEquals("only that divider moved", leaf("main", 62.0), editor.live.layout.wide.nodeAt(listOf(0)))
        editor.run(EditOp.BalanceDivider(divider)).rejected(Stage.REQUEST)
        editor.run(EditOp.Undo).committed()
        assertTrue(editor.live.sameContentAs(study))
        editor.run(EditOp.BalanceDivider(DividerRef(listOf(0), 0))).rejected(Stage.REQUEST)
    }

    @Test
    fun balancingStopsAtTheMinimumOfTheLargerWindow() {
        val apps = doc(
            listOf(pane("a", tile("clock")), pane("b", tile("clock")), pane("c", app("org.example.maps"))),
            column(row(leaf("a"), leaf("b"), weight = 4.0), leaf("c", 6.0)),
        )
        profile = DisplayProfile("Short", 1200, 380, 160)
        fitProfiles = listOf(profile)
        val editor = editor(apps)
        editor.run(EditOp.BalanceDivider(DividerRef(emptyList(), 0))).committed()
        assertEquals("the app keeps its 200 dp", 200.0, editor.bounds("c").height, 0.01)
    }

    @Test
    fun theSpanAPreviewReadsIsTheOneTheEditorCommitsBy() {
        val spans = DividerSpans(registry)
        val divider = DividerRef(emptyList(), 0)
        val editor = editor()
        for (delta in listOf(-5_000.0, 40.0, -25.0, 5_000.0)) {
            val span = spans.of(editor.live, profile, divider)!!
            assertEquals(editor.bounds("main").width, span.firstDp, 0.01)
            editor.run(EditOp.ResizeDivider(divider, delta)).committed()
            assertEquals(span.after(delta), editor.bounds("main").width, 0.01)
        }
        val span = spans.of(editor.live, profile, divider)!!
        assertTrue(span.movable)
        assertEquals("clock's minimum", 160.0, span.minDp, 0.01)
        assertEquals("trip's minimum", 200.0, span.pairDp - span.maxDp, 0.01)
        assertEquals(0.5, span.copy(firstDp = span.balancedDp).share, 1e-9)
        assertNull(spans.of(editor.live, profile, DividerRef(emptyList(), 1)))
        assertNull(spans.of(editor.live, profile, DividerRef(listOf(0), 0)))
        assertFalse(spans.of(editor.live, DisplayProfile("Tiny", 300, 300, 160), divider)!!.movable)
    }
}
