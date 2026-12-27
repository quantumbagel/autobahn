// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dashboard surface's own edits ([ArrangeIntent]) from intent to saved screen, and what a renderer is told. */
class ArrangeWindowsHomeTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")
    private val store = InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L })

    private fun TestScope.home(): HomeFixture {
        val f = HomeFixture(this, openStore = { OpenedStore(store, null) }, appWindowsOn = true)
        f.controller.start()
        f.send(AppPaneIntent.Mode(on = true))
        runCurrent()
        return f
    }

    /** Sent as the surface sends it: its callback takes [SurfaceIntent]s only. */
    private fun HomeFixture.surface(intent: SurfaceIntent) = send(intent)

    /** Music running in [p1], as `:windows` reports it. */
    private fun TestScope.withMusic(f: HomeFixture) {
        f.send(EditIntent.ChooseContent(p1, music))
        runCurrent()
        val slot = f.state.appPanes.getValue(p1)
        for (s in listOf(HostState.FrameSeen(3), HostState.Interactive(3, "com.example.music/.Main"))) {
            f.send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, s)))
        }
        runCurrent()
        assertEquals(PaneState.INTERACTIVE, f.state.appPanes.getValue(p1).state)
    }

    @Test
    fun aDropOnAnEdgeOrAnotherWindowIsOneSavedChangeWithUndo() = runTest {
        val f = home()
        val start = f.state.document!!
        val drops = listOf(EditIntent.DockPane(p3, Side.START), EditIntent.SwapPanes(p2, p3))
        for (drop in drops) {
            val commits = store.commits
            f.surface(drop)
            runCurrent()
            assertEquals(commits + 1, store.commits)
            assertNotEquals(start.layout.wide, f.state.document!!.layout.wide)
            assertEquals(start.layout.panes, f.state.document!!.layout.panes)
            assertTrue(f.state.notice!!.offerUndo)

            f.send(EditIntent.Undo)
            runCurrent()
            assertEquals(start.layout, f.state.document!!.layout)
        }
    }

    @Test
    fun aDropOnTheCarIsPlannedOnTheCarsArrangement() = runTest {
        val f = home()
        val portrait = f.state.document!!.layout.portrait
        val phone = f.state.document
        f.connectCar()
        f.send(OnDisplay(DisplayProfiles.WIDE_CAR, EditIntent.DockPane(p3, Side.START)))
        runCurrent()
        assertEquals(p3, f.onCar.document!!.layout.wide.leaves().first())
        assertEquals(portrait, f.onCar.document!!.layout.portrait)
        assertEquals(phone, f.state.document)
    }

    @Test
    fun aMinimizedAppKeepsItsRunningAttemptAndTheSizeItComesBackTo() = runTest {
        val f = home()
        withMusic(f)
        val solver = LayoutSolver()
        val before = f.state.document!!
        val slot = f.state.appPanes.getValue(p1)
        val cell = solver.solve(before, f.profile).pane(p1)!!
        assertNull(f.state.minimized)
        assertEquals(emptyList<Any>(), before.minimizedSlots(solver, f.profile))

        f.surface(EditIntent.MinimizePane(p1))
        runCurrent()
        assertFalse(p1 in solver.solve(f.state.document!!, f.profile).panes.map { it.id })
        // The same number and generation, so the view the host keeps composed is the same pane to `:windows`.
        assertEquals(MinimizedWindow(p1, music, slot), f.state.minimized)
        assertEquals(listOf(cell), f.state.document!!.minimizedSlots(solver, f.profile))

        f.surface(EditIntent.RestorePane(p1))
        runCurrent()
        assertNull(f.state.minimized)
        assertEquals(before.layout, f.state.document!!.layout)
        assertEquals("the app was never asked to start again", slot, f.state.appPanes.getValue(p1))
        assertNotEquals(NoticeKind.PANE_FAILED, f.state.notice!!.kind)
    }

    @Test
    fun aRestoredAppThatHasToStartAgainIsWaitedFor() = runTest {
        val f = home()
        withMusic(f)
        val slot = f.state.appPanes.getValue(p1)
        f.surface(EditIntent.MinimizePane(p1))
        // A host that let go of the view: the pane gets a new attempt and is not lost.
        f.send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, HostState.Closed)))
        runCurrent()
        assertTrue(f.state.minimized!!.app!!.generation > slot.generation)

        f.surface(EditIntent.RestorePane(p1))
        runCurrent()
        val request = store.read().head.requestId!!
        assertTrue(f.controller.editor!!.outcome(request) is EditOutcome.Pending)
        val again = f.state.appPanes.getValue(p1)
        for (s in listOf(HostState.FrameSeen(4), HostState.Interactive(4, "com.example.music/.Main"))) {
            f.send(AppPaneIntent.Event(PaneEvent.StateChanged(again.number, again.generation, s)))
        }
        runCurrent()
        assertEquals(EditOutcome.AllAppeared(request, setOf(p1)), f.controller.editor!!.outcome(request))
    }

    @Test
    fun aRetryOfAMinimizedWindowNeverCountsAsAppeared() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(p1, music))
        runCurrent()
        val slot = f.state.appPanes.getValue(p1)
        f.send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, HostState.Failed("the app closed"))))
        runCurrent()
        val failed = f.state.notice!!.recovery!!
        f.surface(EditIntent.MinimizePane(p1))
        f.send(AppPaneIntent.Retry(failed.requestId, p1))
        runCurrent()
        assertTrue(f.controller.editor!!.outcome(failed.requestId) is EditOutcome.PaneFailed)
        assertEquals("no attempt nobody waits for", slot.generation, f.state.appPanes.getValue(p1).generation)
        assertEquals(HomeController.RETRY_MINIMIZED, f.state.notice!!.detail)

        // Back on screen it says again that the app did not appear, and this Retry is waited for.
        f.surface(EditIntent.RestorePane(p1))
        runCurrent()
        assertEquals(NoticeKind.PANE_FAILED, f.state.notice!!.kind)
        val again = f.state.notice!!.recovery!!
        f.send(AppPaneIntent.Retry(again.requestId, p1))
        runCurrent()
        assertTrue(f.state.appPanes.getValue(p1).generation > slot.generation)
        assertTrue(f.controller.editor!!.outcome(again.requestId) is EditOutcome.Pending)
    }

    @Test
    fun hostedWindowControlsToggleWithoutEditingAndTheMenuEntersEditWithoutReplacing() = runTest {
        val f = home()
        withMusic(f)
        val before = f.state.document!!
        val generation = f.state.appPanes.getValue(p1).generation
        f.surface(SurfaceIntent.PaneControl(p1, PaneAction.FULLSCREEN))
        runCurrent()
        assertEquals(p1, f.state.document!!.fullscreen)
        assertFalse(f.state.editing)
        f.surface(SurfaceIntent.PaneControl(p1, PaneAction.RESTORE))
        runCurrent()
        assertNull(f.state.document!!.fullscreen)
        assertFalse(f.state.editing)
        val restored = f.state.document!!
        assertEquals(before.layout, restored.layout)
        f.surface(SurfaceIntent.WindowMenu(p1))
        runCurrent()
        assertTrue(f.state.editing)
        assertNull(f.state.sheet)
        assertEquals(restored, f.state.document)
        assertEquals(generation, f.state.appPanes.getValue(p1).generation)
    }

    @Test
    fun backAndASwapInProgressForgetAWindowThatIsMinimized() = runTest {
        val f = home()
        withMusic(f)
        f.send(SurfaceIntent.AppPaneTouched(p1))
        f.send(SurfaceIntent.PaneControl(p1, PaneAction.SWAP))
        runCurrent()
        assertEquals(p1, f.state.focusedApp)
        assertEquals(p1, f.state.swapSource)

        f.surface(EditIntent.MinimizePane(p1))
        runCurrent()
        assertNull(f.state.focusedApp)
        assertNull(f.state.swapSource)
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals("Back is not sent to an app nobody sees", emptyList<String>(), f.appCalls)
    }

    @Test
    fun thePinOfAMinimizedAppSaysSoAndRestoresIt() = runTest {
        val f = home()
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        withMusic(f)
        f.surface(EditIntent.MinimizePane(p1))
        runCurrent()
        assertEquals(RailAppState.MINIMIZED, f.state.railStatus(talkOpen = false).apps["com.example.music"])

        f.send(SurfaceIntent.RailTapped(RailItem.App(Shortcut("com.example.music", "Music"))))
        runCurrent()
        assertNull(f.state.minimized)
        assertNull("restored to its place, not full screen", f.state.document!!.fullscreen)
        assertEquals(RailAppState.IN_WINDOW, f.state.railStatus(talkOpen = false).apps["com.example.music"])
        assertEquals(emptyList<HomeEffect>(), effects)
    }

    @Test
    fun restoringFromASheetClosesItOnThatDisplayOnly() = runTest {
        val f = home()
        val car = DisplayProfiles.WIDE_CAR
        f.connectCar(car)
        f.sendOnCar(EditIntent.MinimizePane(p2), ShellIntent.OpenSheet(Sheet.Screens), EditIntent.RestorePane(p2))
        f.send(ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        assertNull(f.onCar.minimized)
        assertNull(f.onCar.sheet)
        assertEquals("the phone's sheet stays", Sheet.Screens, f.state.sheetFor(onCar = false))

        f.send(EditIntent.MinimizePane(p2), EditIntent.RestorePane(p2))
        runCurrent()
        assertNull(f.state.sheet)
    }

    @Test
    fun aDividerPreviewedByTheSurfaceIsSavedOnceOnRelease() = runTest {
        val f = home()
        val divider = DividerRef(emptyList(), 0)
        val start = f.state.document!!
        val commits = store.commits
        f.surface(EditIntent.MoveDivider(divider, 60.0, start.revision))
        runCurrent()
        assertEquals(commits + 1, store.commits)
        assertFalse(f.state.unsaved)
        val released = f.state.document!!.layout

        f.send(EditIntent.Undo)
        runCurrent()
        assertEquals("one step takes the whole drag back", start.layout, f.state.document!!.layout)

        // The older way, step by step, ends at the same place.
        repeat(3) { f.surface(SurfaceIntent.DividerDragged(divider, 20.0)) }
        f.surface(SurfaceIntent.DividerReleased)
        runCurrent()
        val solver = LayoutSolver()
        fun width(layout: dev.quantumbagel.autobahn.core.screen.ScreenLayout) =
            solver.solve(start.copy(layout = layout), f.profile).pane(p1)!!.boundsDp.width
        assertEquals(width(released), width(f.state.document!!.layout), 0.01)
    }

    @Test
    fun aDividerReleasedAfterTheLayoutChangedIsRefused() = runTest {
        val f = home()
        val seen = f.state.document!!.revision
        f.send(EditIntent.SwapPanes(p1, p3))
        runCurrent()
        val changed = f.state.document!!
        f.surface(EditIntent.MoveDivider(DividerRef(emptyList(), 0), 60.0, seen))
        runCurrent()
        assertEquals(changed, f.state.document)
        assertEquals(NoticeKind.REJECTED_REVISION, f.state.notice!!.kind)
    }

    @Test
    fun balancingADividerIsOneSavedChange() = runTest {
        val f = home()
        val divider = DividerRef(emptyList(), 0)
        f.surface(EditIntent.MoveDivider(divider, 90.0, f.state.document!!.revision))
        runCurrent()
        f.surface(EditIntent.BalanceDivider(divider, f.state.document!!.revision))
        runCurrent()
        val solved = LayoutSolver().solve(f.state.document!!, f.profile)
        assertEquals(solved.pane(p1)!!.boundsDp.width, solved.pane(p2)!!.boundsDp.width, 0.01)
        assertTrue(f.state.notice!!.offerUndo)
    }

    @Test
    fun everyArrangingIntentWorksWhileParkIsUnknown() = runTest {
        val f = home()
        val divider = DividerRef(emptyList(), 0)
        f.send(EditIntent.MinimizePane(p2))
        runCurrent()
        assertEquals(p2, f.state.document!!.layout.minimized)
        f.localMonitor.onLink(LinkEvent.LinkUp("trip"))
        runCurrent()
        assertTrue(f.state.drive.restricted)
        val intents: List<(Long) -> ArrangeIntent> = listOf(
            { EditIntent.SwapPanes(p1, p3) },
            { EditIntent.DockPane(p3, Side.END) },
            { EditIntent.RestorePane(p2) },
            { EditIntent.MoveDivider(divider, 40.0, it) },
            { EditIntent.BalanceDivider(divider, it) },
        )
        for (intent in intents) {
            val before = f.state.document!!
            f.surface(intent(before.revision))
            runCurrent()
            assertNotEquals("${intent(before.revision)} ${f.state.notice}", before.layout, f.state.document!!.layout)
        }
    }

    @Test
    fun givingADisplayItsOwnArrangementKeepsTheMinimizedWindowInIt() = runTest {
        val f = home()
        f.send(ShellIntent.EnterEdit, ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        f.send(ShellIntent.OwnArrangement(own = false), EditIntent.MinimizePane(p2))
        f.send(ShellIntent.OwnArrangement(own = true))
        runCurrent()
        val layout = f.state.document!!.layout
        assertEquals(setOf(p1, p2, p3), layout.compact!!.leaves().toSet())
        assertEquals(p2, layout.minimized)
    }
}
