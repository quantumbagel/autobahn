// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.FakeClock
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.compat.CompatProfiles
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.rowDoc
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ProblemCode
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenEditorTest {
    private val clock = FakeClock()
    private val registry = TileRegistry.builtIn()
    private var profile: DisplayProfile = DisplayProfiles.WIDE_CAR
    private var fitProfiles: List<DisplayProfile>? = null
    private var drive = DriveState.PARKED_VERIFIED
    private val music = app("org.example.music", HostingMode.SYSTEM_SPLIT, "Music")
    private var n = 0

    private val cooperatingOnly = CapabilityCheck { c ->
        if (c is PaneContent.App && c.mode == HostingMode.EMBEDDED && c.packageName != "dev.autobahn.probe") {
            CapabilityVerdict.Unsupported("${c.label ?: c.packageName} has not opted in to running inside Autobahn; use split screen or a shortcut.")
        } else {
            CapabilityVerdict.Supported
        }
    }

    private fun setup(
        start: ScreenDocument = rowDoc(tile("clock"), tile("trip")),
        capability: CapabilityCheck = cooperatingOnly
    ): Pair<InMemoryScreenStore, ScreenEditor> {
        val store = InMemoryScreenStore(start, clock)
        return store to editor(store, capability)
    }

    private fun editor(store: InMemoryScreenStore, capability: CapabilityCheck = cooperatingOnly) = ScreenEditor(
        store = store,
        registry = registry,
        clock = clock,
        activeProfile = { profile },
        driving = ParkGate { drive },
        capability = capability,
        fitProfiles = { fitProfiles ?: listOf(profile) },
    )

    private fun ScreenEditor.request(
        op: EditOp,
        base: Long = live.revision,
        temporary: Boolean = false,
        source: EditSource = EditSource.TOUCH
    ) =
        EditRequest("r${++n}", source, base, op, temporary)

    private fun ScreenEditor.run(
        op: EditOp,
        temporary: Boolean = false,
        source: EditSource = EditSource.TOUCH
    ): EditResult =
        submit(request(op, temporary = temporary, source = source))

    private fun EditResult.committed(): EditResult.Committed =
        this as? EditResult.Committed ?: throw AssertionError("expected a commit, got $this")

    private fun EditResult.rejected(stage: Stage): EditResult.Rejected {
        val r = this as? EditResult.Rejected ?: throw AssertionError("expected a rejection at $stage, got $this")
        assertEquals(r.reason, stage, r.stage)
        return r
    }

    // ---------------------------------------------------------------- commit and observed outcome

    @Test
    fun anAddedPaneIsSavedAndTheOutcomeResolvesWhenTheHostSeesIt() {
        val (store, editor) = setup()
        val r = editor.run(EditOp.AddPane(music)).committed()
        assertEquals(2L, r.revision)
        assertEquals(setOf(id("p1")), r.affectedPanes)
        assertEquals(2L, store.read().head.revision)
        assertEquals(EditOutcome.Pending(r.requestId, setOf(id("p1"))), editor.outcome(r.requestId))
        assertEquals(
            EditOutcome.AllAppeared(r.requestId, setOf(id("p1"))),
            editor.report(r.requestId, id("p1"), PaneObservation.Appeared)
        )
    }

    @Test
    fun aPaneThatFailsToAppearIsNamedWithRetryAndRestore() {
        val start = rowDoc(tile("clock"), tile("trip"))
        val (_, editor) = setup(start)
        val r = editor.run(EditOp.AddPane(music)).committed()
        val failed = editor.report(
            r.requestId,
            id("p1"),
            PaneObservation.Failed("Music is not installed.")
        ) as EditOutcome.PaneFailed
        assertEquals(listOf(PaneFailure(id("p1"), "Music is not installed.")), failed.failures)
        assertEquals(listOf(RecoveryAction.Retry(id("p1")), RecoveryAction.Restore(1)), failed.actions)
        assertTrue("the layout stays saved", editor.saved.layout.content(id("p1")) != null)

        assertEquals(music, editor.retry(r.requestId, id("p1")))
        assertEquals(EditOutcome.Pending(r.requestId, setOf(id("p1"))), editor.outcome(r.requestId))
        editor.report(r.requestId, id("p1"), PaneObservation.Failed("still missing"))

        val restore = requireNotNull(editor.restoreRequest(r.requestId, "restore-1", EditSource.TOUCH))
        assertEquals(EditOp.RestoreRevision(1), restore.op)
        editor.submit(restore).committed()
        assertTrue(editor.live.sameContentAs(start))
    }

    @Test
    fun aPaneNeverReportedFailsAfterTheTimeout() {
        val (_, editor) = setup()
        val r = editor.run(EditOp.AddPane(music)).committed()
        clock.advance(ScreenEditor.OUTCOME_TIMEOUT_MILLIS - 1)
        assertEquals(emptyList<Any>(), editor.expireOutcomes())
        clock.advance(1)
        val failed = editor.expireOutcomes().single() as EditOutcome.PaneFailed
        assertTrue(failed.failures.single().reason.contains("didn't appear within 15 seconds"))
        // A late report after the timeout changes nothing.
        assertEquals(failed, editor.report(r.requestId, id("p1"), PaneObservation.Appeared))
    }

    @Test
    fun anEditThatChangesNoContentResolvesAtOnce() {
        val (_, editor) = setup()
        val r = editor.run(EditOp.SwapPanes(id("a"), id("b"))).committed()
        assertEquals(EditOutcome.AllAppeared(r.requestId, emptySet()), editor.outcome(r.requestId))
    }

    // ---------------------------------------------------------------- idempotency and revisions

    @Test
    fun aRepeatedRequestIdReturnsTheRecordedResultAndNeverRunsTwice() {
        val (store, editor) = setup()
        val request = editor.request(EditOp.AddPane(music))
        val first = editor.submit(request)
        assertSame(first, editor.submit(request))
        assertSame(
            first,
            editor.submit(request.copy(op = EditOp.ClosePane(id("a")), baseRevision = editor.live.revision))
        )
        assertEquals(1, store.commits)
        assertEquals(3, editor.live.layout.panes.size)
    }

    @Test
    fun aRejectedRequestIdStaysRejected() {
        val (store, editor) = setup()
        val request = editor.request(EditOp.ClosePane(id("zz")))
        editor.submit(request).rejected(Stage.REQUEST)
        editor.submit(request).rejected(Stage.REQUEST)
        assertEquals(0, store.commits)
    }

    @Test
    fun aCommittedRequestIsRecognisedAfterARestart() {
        val (store, editor) = setup()
        val request = editor.request(EditOp.AddPane(music))
        val first = editor.submit(request).committed()
        val restarted = editor(store)
        val again = restarted.submit(request).committed()
        assertEquals(first.revision, again.revision)
        assertEquals(1, store.commits)
    }

    @Test
    fun aStaleBaseRevisionIsRejectedNotMerged() {
        val (store, editor) = setup()
        val stale = editor.request(EditOp.SetTheme(ThemeRef(accent = "#112233")))
        editor.run(EditOp.SwapPanes(id("a"), id("b"))).committed()
        val r = editor.submit(stale).rejected(Stage.REVISION)
        assertEquals("Your layout changed in the meantime. Check it and try again.", r.reason)
        assertEquals(ThemeRef(), editor.live.theme)
        assertEquals(1, store.commits)
    }

    @Test
    fun aStaleRequestNamingAPaneThatIsGoneIsReportedAsStale() {
        val (_, editor) = setup()
        val stale = editor.request(EditOp.ReplaceContent(id("b"), tile("vehicle")))
        editor.run(EditOp.ClosePane(id("b"))).committed()
        editor.submit(stale).rejected(Stage.REVISION)
        editor.run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).rejected(Stage.REQUEST)
    }

    // ---------------------------------------------------------------- stage order and checks

    @Test
    fun capabilityIsCheckedBeforeDriving() {
        val (_, editor) = setup()
        drive = DriveState.MOVING
        val r = editor.run(EditOp.AddPane(app("org.example.music", HostingMode.EMBEDDED, "Music")))
            .rejected(Stage.CAPABILITY)
        assertTrue(r.reason.contains("has not opted in"))
        drive = DriveState.PARKED_VERIFIED
        editor.run(EditOp.AddPane(app("dev.autobahn.probe", HostingMode.EMBEDDED))).committed()
    }

    @Test
    fun drivingIsCheckedBeforeFitAndFitBeforeRevision() {
        val (_, editor) = setup(rowDoc(tile("clock"), tile("trip"), tile("vehicle"), tile("counter")))
        drive = DriveState.MOVING
        editor.run(EditOp.AddPane(tile("clock"))).rejected(Stage.DRIVING)
        drive = DriveState.PARKED_VERIFIED
        val stale = editor.request(EditOp.AddPane(tile("clock")), base = 0)
        val fit = editor.submit(stale).rejected(Stage.FIT)
        assertEquals(ProblemCode.TOO_MANY_PANES, fit.problems.first().code)
    }

    @Test
    fun whileMovingOnlySimpleEditsWithoutAppsOrDistractingTilesGoThrough() {
        val (_, editor) = setup()
        editor.run(EditOp.SaveAs("Plain")).committed()
        editor.run(EditOp.ReplaceContent(id("b"), tile("places"))).committed()
        editor.run(EditOp.SaveAs("Browse")).committed()
        editor.run(EditOp.ReplaceContent(id("b"), music)).committed()
        editor.run(EditOp.SaveAs("Music")).committed()

        drive = DriveState.MOVING
        val detailed = editor.run(EditOp.SwapPanes(id("a"), id("b"))).rejected(Stage.DRIVING)
        assertEquals("Park to edit your layout.", detailed.reason)
        editor.run(EditOp.SwitchTo("Plain")).committed()
        assertTrue(
            editor.run(EditOp.SwitchTo("Browse")).rejected(Stage.DRIVING).reason == "Park to see Navigation."
        )
        assertEquals("Park to open apps in a window.", editor.run(EditOp.SwitchTo("Music")).rejected(Stage.DRIVING).reason)
        editor.run(EditOp.ClosePane(id("a"))).committed()

        drive = DriveState.UNKNOWN
        assertEquals(
            "Can't confirm Park. Editing is off.",
            editor.run(EditOp.AddPane(tile("clock"))).rejected(Stage.DRIVING).reason,
        )
        drive = DriveState.OFF_TRIP
        editor.run(EditOp.AddPane(tile("clock"))).committed()
    }

    @Test
    fun aFitRejectionNamesThePaneAndTheDisplay() {
        // Places keeps 280 dp and Trip 200 dp however far they shrink, which leaves no 280 dp for an app on 800 dp.
        val panes = listOf(pane("a", tile("places")), pane("b", tile("vehicle")), pane("c", tile("trip")))
        val (store, editor) = setup(doc(panes, row(leaf("a", 5.2), leaf("b", 3.5), leaf("c", 3.75))))
        fitProfiles = listOf(DisplayProfiles.WIDE_CAR, DisplayProfiles.COMPACT)
        val r = editor.run(EditOp.ReplaceContent(id("b"), music)).rejected(Stage.FIT)
        assertEquals("Music needs more room on Compact car.", r.reason)
        assertEquals(id("b"), r.problems.single().pane)
        assertEquals(0, store.commits)
    }

    @Test
    fun aScreenThatStoppedFittingCanBeRepairedButNotMadeWorse() {
        val panes =
            listOf(pane("a", tile("clock")), pane("b", music), pane("c", tile("vehicle")), pane("d", tile("trip")))
        val (_, editor) = setup(doc(panes, row(leaf("a"), leaf("b", 2.0), leaf("c"), leaf("d"))))
        assertEquals(emptyList<Any>(), editor.liveProblems())
        profile = DisplayProfiles.COMPACT
        assertTrue(editor.liveProblems().isNotEmpty())
        editor.run(EditOp.ClosePane(id("c"))).committed()
        val worse = editor.run(EditOp.ReplaceContent(id("a"), tile("places"))).rejected(Stage.FIT)
        assertEquals(id("a"), worse.problems.single().pane)
    }

    // ---------------------------------------------------------------- temporary, Save, Undo, Reset, named screens

    @Test
    fun aTemporaryChangeIsLiveButUnsavedUntilSave() {
        val (store, editor) = setup()
        val t = editor.run(EditOp.SetWeights(emptyList(), listOf(1.0, 3.0)), temporary = true).committed()
        assertTrue(t.temporary)
        assertTrue(editor.hasUnsavedChanges)
        assertEquals(0, store.commits)
        assertEquals(
            listOf(1.0, 1.0),
            (editor.saved.layout.wide as dev.quantumbagel.autobahn.core.screen.LayoutNode.Split).children.map { it.weight })
        val saved = editor.run(EditOp.Save).committed()
        assertEquals(t.revision, saved.revision)
        assertEquals(1, store.commits)
        assertFalse(editor.hasUnsavedChanges)
        assertEquals(editor.live, editor.saved)
        editor.run(EditOp.Save).rejected(Stage.REQUEST)
    }

    @Test
    fun undoDiscardsTemporaryChangesAndReturnsToTheSavedRevision() {
        val (store, editor) = setup()
        val before = editor.live
        editor.run(EditOp.SwapPanes(id("a"), id("b")), temporary = true).committed()
        editor.run(EditOp.AddPane(tile("vehicle")), temporary = true).committed()
        val undo = editor.run(EditOp.Undo).committed()
        assertEquals(before, editor.live)
        assertEquals(before.revision, undo.revision)
        assertEquals(0, store.commits)
        // The next change gets a number never used before, not one of the discarded ones.
        assertTrue(editor.run(EditOp.SwapPanes(id("a"), id("b"))).committed().revision > undo.previousRevision)
    }

    @Test
    fun undoWalksBackAndUndoOfUndoStepsFurtherWhileRestoreReversesIt() {
        val (_, editor) = setup()
        for (i in 1..3) editor.run(EditOp.SetTheme(ThemeRef(accent = "#00000$i"))).committed()
        assertEquals("#000002", accentAfter(editor, EditOp.Undo))
        val second = editor.run(EditOp.Undo).committed()
        assertEquals("#000001", editor.live.theme.accent)
        assertEquals(ThemeRef().accent, accentAfter(editor, EditOp.Undo))
        assertFalse(editor.undoAvailable)
        assertEquals("Nothing to undo.", editor.run(EditOp.Undo).rejected(Stage.REQUEST).reason)
        // Reversing the second Undo: restore the screen as it was just before it.
        editor.run(EditOp.RestoreRevision(second.previousRevision)).committed()
        assertEquals("#000002", editor.live.theme.accent)
        assertTrue(editor.undoAvailable)
    }

    private fun accentAfter(editor: ScreenEditor, op: EditOp): String {
        editor.run(op).committed()
        return editor.live.theme.accent
    }

    @Test
    fun undoIsTwentyStepsDeep() {
        val (_, editor) = setup()
        for (i in 1..25) editor.run(EditOp.SetTheme(ThemeRef(accent = "#0000%02d".format(i)))).committed()
        repeat(20) { editor.run(EditOp.Undo).committed() }
        assertEquals("#000005", editor.live.theme.accent)
        editor.run(EditOp.Undo).rejected(Stage.REQUEST)
    }

    @Test
    fun resetBringsBackTheDefaultScreenAndCanBeUndone() {
        val (_, editor) = setup()
        val custom = editor.live
        editor.run(EditOp.Reset).committed()
        assertTrue(editor.live.sameContentAs(DefaultScreens.standard()))
        editor.run(EditOp.Undo).committed()
        assertTrue(editor.live.sameContentAs(custom))
    }

    @Test
    fun aNamedScreenCanBeSavedLeftAndSwitchedBackTo() {
        val (store, editor) = setup()
        editor.run(EditOp.SetWeights(emptyList(), listOf(1.0, 2.0)), temporary = true).committed()
        editor.run(EditOp.SaveAs("  Weekend ")).committed()
        assertFalse(editor.hasUnsavedChanges)
        assertEquals(listOf("Weekend"), editor.namedScreens)
        val weekend = editor.live.layout
        editor.run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).committed()
        editor.run(EditOp.SwitchTo("weekend")).committed()
        assertEquals(weekend, editor.live.layout)
        assertEquals("Weekend", editor.live.activeScreen)
        val missing = editor.run(EditOp.SwitchTo("Commute")).rejected(Stage.REQUEST)
        assertEquals("No layout called Commute.", missing.reason)
        assertEquals(listOf("Weekend"), store.read().named.map { it.name })
    }

    // ---------------------------------------------------------------- rail

    @Test
    fun homeBackAndTalkCannotBeUnpinnedButShortcutsCan() {
        val (_, editor) = setup()
        assertEquals(
            "Home, Back and Talk stay on the rail.",
            editor.run(EditOp.UnpinShortcut("home")).rejected(Stage.REQUEST).reason
        )
        editor.run(EditOp.UnpinShortcut("back")).rejected(Stage.REQUEST)
        editor.run(EditOp.UnpinShortcut("talk")).rejected(Stage.REQUEST)
        editor.run(EditOp.PinShortcut("org.example.maps", "Maps")).committed()
        editor.run(EditOp.PinShortcut("org.example.maps")).rejected(Stage.REQUEST)
        editor.run(EditOp.PinShortcut("org.example.radio", index = 0)).committed()
        assertEquals(
            listOf("home", "app:org.example.radio", "app:org.example.maps", "back", "talk"),
            editor.live.rail.items.map { it.id })
        editor.run(EditOp.UnpinShortcut("app:org.example.maps")).committed()
        assertEquals(listOf("home", "app:org.example.radio", "back", "talk"), editor.live.rail.items.map { it.id })
    }

    @Test
    fun aFifthShortcutDoesNotFit() {
        val (_, editor) = setup()
        for (i in 1..4) editor.run(EditOp.PinShortcut("org.example.app$i")).committed()
        assertEquals(
            ProblemCode.RAIL_CROWDED,
            editor.run(EditOp.PinShortcut("org.example.app5")).rejected(Stage.FIT).problems.first().code
        )
    }

    @Test
    fun pinningAnAppTheDeviceCannotOpenIsACapabilityRejection() {
        val (_, editor) = setup(capability = CapabilityCheck { c ->
            if (c is PaneContent.App && c.packageName == "org.example.gone") CapabilityVerdict.Unsupported("That app is not installed.") else CapabilityVerdict.Supported
        })
        editor.run(EditOp.PinShortcut("org.example.gone")).rejected(Stage.CAPABILITY)
    }

    // ---------------------------------------------------------------- arranging

    @Test
    fun aDividerDragStopsAtEachSidesMinimum() {
        val (_, editor) = setup()
        val divider = DividerRef(emptyList(), 0)
        editor.run(EditOp.ResizeDivider(divider, -1000.0)).committed()
        val solver = LayoutSolver()
        assertEquals(160.0, solver.solve(editor.live, profile).pane(id("a"))!!.boundsDp.width, 0.01)
        assertTrue(
            editor.run(EditOp.ResizeDivider(divider, -10.0))
                .rejected(Stage.REQUEST).reason.contains("already as small as it can be")
        )
        editor.run(EditOp.ResizeDivider(divider, 5000.0)).committed()
        assertEquals(200.0, solver.solve(editor.live, profile).pane(id("b"))!!.boundsDp.width, 0.01)
    }

    @Test
    fun moveAndSwapKeepPaneIdsAndContent() {
        val (_, editor) = setup(rowDoc(tile("clock"), tile("trip"), tile("vehicle")))
        val panes = editor.live.layout.panes
        editor.run(EditOp.SwapPanes(id("a"), id("c"))).committed()
        assertEquals(listOf(id("c"), id("b"), id("a")), editor.live.layout.wide.leaves())
        editor.run(EditOp.MovePane(id("c"), beside = id("a"), side = Side.BOTTOM)).committed()
        assertEquals(listOf(id("b"), id("a"), id("c")), editor.live.layout.wide.leaves())
        assertEquals(panes, editor.live.layout.panes)
        editor.run(EditOp.MovePane(id("a"), beside = id("a"), side = Side.END)).rejected(Stage.REQUEST)
    }

    @Test
    fun fullscreenAndExitChangeOnlyWhatIsShown() {
        val (_, editor) = setup()
        editor.run(EditOp.Fullscreen(id("b"))).committed()
        assertEquals(id("b"), editor.live.fullscreen)
        editor.run(EditOp.ExitFullscreen).committed()
        assertNull(editor.live.fullscreen)
        editor.run(EditOp.ExitFullscreen).rejected(Stage.REQUEST)
        editor.run(EditOp.Fullscreen(id("b"))).committed()
        editor.run(EditOp.ClosePane(id("b"))).committed()
        assertNull(editor.live.fullscreen)
    }

    @Test
    fun closingTheLastPaneLeavesAnEmptyPane() {
        val (_, editor) = setup(rowDoc(tile("clock")))
        editor.run(EditOp.ClosePane(id("a"))).committed()
        assertEquals(PaneContent.Empty, editor.live.layout.content(id("a")))
    }

    @Test
    fun aCompactArrangementIsEditedOnCompactDisplaysOnly() {
        val (_, editor) = setup(rowDoc(tile("clock"), tile("trip")))
        editor.run(
            EditOp.SetArrangement(
                dev.quantumbagel.autobahn.core.screen.SizeClass.COMPACT,
                dev.quantumbagel.autobahn.core.column(leaf("a"), leaf("b"))
            )
        ).committed()
        profile = DisplayProfiles.COMPACT
        editor.run(EditOp.SwapPanes(id("a"), id("b"))).committed()
        assertEquals(listOf(id("b"), id("a")), editor.live.layout.compact!!.leaves())
        assertEquals(listOf(id("a"), id("b")), editor.live.layout.wide.leaves())
        // A pane added on compact lands in both arrangements, so every arrangement keeps every pane.
        editor.run(EditOp.AddPane(tile("vehicle"), beside = id("a"))).committed()
        assertTrue(id("p1") in editor.live.layout.wide.leaves() && id("p1") in editor.live.layout.compact!!.leaves())
    }

    @Test
    fun aCompanionBesideALoneAmazonMusicGetsAmazonsPreferredWidth() {
        val (_, editor) = setup(rowDoc(app("com.amazon.mp3", HostingMode.SYSTEM_SPLIT, "Amazon Music")))
        editor.run(EditOp.AddPane(tile("clock"))).committed()
        val solved = LayoutSolver(CompatProfiles.builtIn()).solve(editor.live, profile)
        assertEquals(374.4, solved.pane(id("a"))!!.boundsDp.width, 0.01)
    }

    @Test
    fun tileContentGetsTheTilesDefaultConfig() {
        val (_, editor) = setup()
        editor.run(EditOp.ReplaceContent(id("b"), tile("vehicle"))).committed()
        assertEquals(PaneContent.Tile("vehicle", mapOf("reading" to "speed")), editor.live.layout.content(id("b")))
        editor.run(EditOp.ReplaceContent(id("b"), tile("vehicle", mapOf("reading" to "fuel")))).committed()
        assertEquals(PaneContent.Tile("vehicle", mapOf("reading" to "fuel")), editor.live.layout.content(id("b")))
    }
}
