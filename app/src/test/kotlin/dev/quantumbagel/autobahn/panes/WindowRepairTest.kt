// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A window whose app failed is repaired from the window itself, whatever made it fail. */
class WindowRepairTest {
    private val first = PaneId("p1")
    private val pkg = "com.example.music"
    private val music = PaneContent.App(pkg, HostingMode.EMBEDDED, "Music")

    private fun TestScope.home(): HomeFixture {
        val f = HomeFixture(this, installed = setOf(pkg, "com.example.maps"), appWindowsOn = true)
        f.controller.start()
        f.send(AppPaneIntent.Mode(true), EditIntent.ChooseContent(first, music))
        runCurrent()
        return f
    }

    private fun HomeFixture.slot() = state.appPanes.getValue(first)

    private fun HomeFixture.event(state: HostState) =
        send(AppPaneIntent.Event(PaneEvent.StateChanged(slot().number, slot().generation, state)))

    private fun HomeFixture.runs() {
        event(HostState.FrameSeen(3))
        event(HostState.Interactive(3, "$pkg/.Main"))
    }

    private fun HomeFixture.render(onPhone: Boolean = true) =
        AppPanePresenter.render(first, pkg, "Music", state.appContext(onPhone), interactive = true)

    private val on = ModeState.On("1", emptySet())

    private fun HomeFixture.cover(onPhone: Boolean = true) =
        WindowCovers.of(render(onPhone), WindowSituation(on, onPhone = onPhone))

    /** The app ran, so no edit waits for it any more, and then it failed: as after a session start. */
    private fun TestScope.failedLater(): HomeFixture {
        val f = home()
        f.runs()
        runCurrent()
        f.event(HostState.Failed("no picture", PaneFailure.NO_FRAME))
        runCurrent()
        assertEquals(PaneState.FAILED, f.slot().state)
        assertNull("no edit offers a retry", f.state.notice?.recovery)
        return f
    }

    private fun retry() = SurfaceIntent.AppPaneButton(first, AppPaneAction.RETRY)

    @Test
    fun aWindowThatFailedWithoutAnEditOffersTryAgainOnBothDisplays() = runTest {
        val f = failedLater()
        f.send(AppPaneIntent.Host(onCar = true))
        runCurrent()
        val onCar = f.cover(onPhone = false)!!
        assertEquals(R.string.window_failed, onCar.message)
        assertEquals(R.string.pane_failure_no_frame, onCar.detail)
        assertEquals(CoverAction.TRY_AGAIN, onCar.action)
        f.send(AppPaneIntent.Host(onCar = false))
        runCurrent()
        assertEquals(CoverAction.TRY_AGAIN, f.cover()!!.action)

        val failed = f.slot()
        f.send(retry())
        runCurrent()
        assertTrue("a new attempt", f.slot().generation > failed.generation)
        assertEquals(PaneState.REQUESTED, f.slot().state)
        assertNull("the window shows the app again", f.cover())
        f.runs()
        runCurrent()
        assertEquals(PaneState.INTERACTIVE, f.slot().state)
    }

    @Test
    fun tryAgainInTheWindowAlsoSettlesTheEditThatPutTheAppThere() = runTest {
        val f = home()
        f.event(HostState.Failed("no display", PaneFailure.NOT_ATTACHED))
        runCurrent()
        val recovery = f.state.notice!!.recovery!!
        val editor = f.controller.editor!!
        assertTrue(editor.outcome(recovery.requestId) is EditOutcome.PaneFailed)

        f.send(retry())
        runCurrent()
        assertTrue(editor.outcome(recovery.requestId) is EditOutcome.Pending)
        assertNull("the bar goes with it", f.state.notice?.recovery)
        f.runs()
        runCurrent()
        assertTrue(editor.outcome(recovery.requestId) is EditOutcome.AllAppeared)

        // It fails later: the edit is settled, and the window can still be tried again.
        f.event(HostState.Failed("gone", PaneFailure.NO_FRAME))
        runCurrent()
        val generation = f.slot().generation
        f.send(retry())
        runCurrent()
        assertTrue(f.slot().generation > generation)
    }

    @Test
    fun choosingTheSameAppAgainTriesItAgainWithoutChangingTheLayout() = runTest {
        val f = failedLater()
        val before = f.state.document
        val failed = f.slot()
        f.send(ShellIntent.OpenSheet(Sheet.ContentPicker(first)))
        // The picker's own name for the app may differ from the saved one.
        f.send(EditIntent.ChooseContent(first, music.copy(label = "Music player")))
        runCurrent()
        assertTrue(f.slot().generation > failed.generation)
        assertEquals(before, f.state.document)
        assertNull(f.state.sheet)

        // While it runs, choosing it again restarts nothing.
        f.runs()
        runCurrent()
        val running = f.slot()
        f.send(EditIntent.ChooseContent(first, music))
        runCurrent()
        assertEquals(running.generation, f.slot().generation)
    }

    @Test
    fun openingTheAppFromAppsOrTheRailTriesItsFailedWindowAgain() = runTest {
        val f = failedLater()
        val failed = f.slot()
        f.send(ShellIntent.OpenApp(pkg, "Music"))
        runCurrent()
        assertTrue(f.slot().generation > failed.generation)
        assertNull("it isn't enlarged as well", f.state.document!!.fullscreen)
    }

    @Test
    fun aTapOnTryAgainThatComesTooLateRestartsNothing() = runTest {
        val f = failedLater()
        f.send(retry())
        runCurrent()
        val second = f.slot()
        f.send(retry())
        runCurrent()
        assertEquals(second.generation, f.slot().generation)
    }

    @Test
    fun anAppThatKeptClosingSaysWhyInWords() = runTest {
        val f = home()
        repeat(3) {
            val s = f.slot()
            f.runs()
            f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null, AppLeftReason.CLOSED)))
            runCurrent()
        }
        assertEquals(PaneState.FAILED, f.slot().state)
        val cover = f.cover()!!
        assertNull(cover.detail)
        assertTrue(cover.sentence!!.startsWith("The app closed 3 times"))
        assertNotNull(cover.action)
    }

    @Test
    fun onlyAFailedLiveWindowIsCovered() = runTest {
        val f = home()
        assertNull("starting", f.cover())
        f.runs()
        runCurrent()
        assertNull("running", f.cover())
        f.event(HostState.Failed("x", PaneFailure.NO_FRAME))
        runCurrent()
        val preview = AppPanePresenter.render(first, pkg, "Music", f.state.appContext(true), interactive = false)
        assertNull("the preview never offers it", WindowCovers.of(preview, WindowSituation(on)))
        assertFalse(f.state.notice?.kind == NoticeKind.INTERNAL_PROBLEM)
    }
}
