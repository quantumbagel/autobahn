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
import dev.quantumbagel.autobahn.home.HomeEffect
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An app that forbids being shown in a window says so, with Open on phone, on both displays. */
class ProtectedAppTest {
    private val pane = PaneId("p1")
    private val pkg = "com.example.music"

    private fun TestScope.home(): HomeFixture {
        val f = HomeFixture(this, appWindowsOn = true)
        f.controller.start()
        f.send(
            AppPaneIntent.Mode(true),
            EditIntent.ChooseContent(pane, PaneContent.App(pkg, HostingMode.EMBEDDED, "Music")),
        )
        runCurrent()
        return f
    }

    private fun HomeFixture.slot() = state.appPanes.getValue(pane)

    private fun HomeFixture.event(make: (Int, Int) -> PaneEvent) =
        send(AppPaneIntent.Event(make(slot().number, slot().generation)))

    private fun HomeFixture.runs() {
        event { n, g -> PaneEvent.StateChanged(n, g, HostState.FrameSeen(3)) }
        event { n, g -> PaneEvent.StateChanged(n, g, HostState.Interactive(3, "$pkg/.Main")) }
    }

    private fun HomeFixture.cover(onPhone: Boolean) = WindowCovers.of(
        AppPanePresenter.render(pane, pkg, "Music", state.appContext(onPhone), interactive = true),
        WindowSituation(ModeState.On("1", emptySet()), onPhone = onPhone),
    )

    private fun button(action: AppPaneAction) = SurfaceIntent.AppPaneButton(pane, action)

    @Test
    fun anAppThatForbidsItFromTheStartIsNotCountedAsRunning() = runTest {
        val f = home()
        val request = f.controller.editor!!
        f.event { n, g -> PaneEvent.StateChanged(n, g, HostState.Failed("x", PaneFailure.PROTECTED)) }
        runCurrent()
        val recovery = f.state.notice!!.recovery!!
        assertTrue(request.outcome(recovery.requestId) is EditOutcome.PaneFailed)
        f.send(AppPaneIntent.Host(onCar = false))
        for (onPhone in listOf(true, false)) {
            val cover = f.cover(onPhone)!!
            assertEquals(R.string.window_protected, cover.message)
            assertEquals(CoverAction.OPEN_ON_PHONE, cover.action)
            assertEquals(CoverAction.TRY_AGAIN, cover.secondAction)
        }
    }

    @Test
    fun aForbiddenScreenInsideARunningAppCanBeLeftAndTheAppGoesOn() = runTest {
        val f = home()
        f.runs()
        f.event { n, g -> PaneEvent.Protected(n, g, on = true) }
        runCurrent()
        val running = f.slot()
        assertEquals(PaneState.INTERACTIVE, running.state)
        assertEquals(R.string.window_protected, f.cover(onPhone = false)!!.message)
        assertEquals(CoverAction.BACK, f.cover(onPhone = false)!!.secondAction)
        f.send(button(AppPaneAction.BACK))
        f.event { n, g -> PaneEvent.Protected(n, g, on = false) }
        runCurrent()
        assertEquals(listOf("back ${running.number}"), f.appCalls)
        assertNull(f.cover(onPhone = false))
        assertEquals("never restarted", running.generation, f.slot().generation)
    }

    @Test
    fun openedOnThePhoneItIsNotFetchedBackUntilSomebodyAsks() = runTest {
        val f = home()
        val launched = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { launched += it } }
        f.runs()
        f.event { n, g -> PaneEvent.Protected(n, g, on = true) }
        runCurrent()
        val running = f.slot()
        f.send(button(AppPaneAction.OPEN_ON_PHONE))
        runCurrent()
        assertEquals(listOf<HomeEffect>(HomeEffect.LaunchApp(pkg, "Music")), launched)
        // Its task moves to the phone, so it leaves the window.
        f.event { n, g -> PaneEvent.AppLeft(n, g, null, AppLeftReason.CLOSED) }
        runCurrent()
        assertEquals("not started here again", running.generation, f.slot().generation)
        assertEquals(CoverAction.TRY_AGAIN, f.cover(onPhone = false)!!.secondAction)
        f.send(button(AppPaneAction.RETRY))
        runCurrent()
        assertTrue(f.slot().generation > running.generation)
        assertNull("a new attempt starts without it", f.cover(onPhone = false))
    }

    @Test
    fun openOnPhoneForAnyOtherReasonLeavesTheWindowAlone() = runTest {
        val f = home()
        f.runs()
        runCurrent()
        f.send(button(AppPaneAction.OPEN_ON_PHONE))
        runCurrent()
        assertEquals(PaneState.INTERACTIVE, f.slot().state)
    }

    @Test
    fun whatAnEarlierAttemptForbadeIsForgotten() = runTest {
        val f = home()
        f.runs()
        runCurrent()
        val old = f.slot()
        f.event { n, g -> PaneEvent.AppLeft(n, g, null, AppLeftReason.CLOSED) }
        runCurrent()
        f.send(AppPaneIntent.Event(PaneEvent.Protected(old.number, old.generation, on = true)))
        runCurrent()
        assertNull(f.cover(onPhone = true))
    }
}
