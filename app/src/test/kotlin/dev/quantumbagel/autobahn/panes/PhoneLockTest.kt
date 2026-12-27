// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Apps in windows stop while the phone is locked. The car says so, and unlocking brings them back without a tap. */
class PhoneLockTest {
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

    private fun HomeFixture.event(state: HostState) =
        send(AppPaneIntent.Event(PaneEvent.StateChanged(slot().number, slot().generation, state)))

    private fun HomeFixture.runs() {
        event(HostState.FrameSeen(3))
        event(HostState.Interactive(3, "$pkg/.Main"))
    }

    private fun HomeFixture.outOfSight() = send(
        AppPaneIntent.Event(PaneEvent.AppLeft(slot().number, slot().generation, null, AppLeftReason.CLOSED)),
    )

    @Test
    fun anAppThatFailedBehindTheLockIsTriedAgainWhenThePhoneOpens() = runTest {
        val f = home()
        f.phoneLocked = true
        f.event(HostState.Failed("not on top", PaneFailure.NOT_CONFIRMED))
        runCurrent()
        val failed = f.slot()
        assertEquals(PaneState.FAILED, failed.state)
        f.phoneLocked = false
        f.send(AppPaneIntent.PhoneOpened(settled = false))
        runCurrent()
        assertTrue(f.slot().generation > failed.generation)
        assertNull("the edit's bar goes too", f.state.notice?.recovery)
    }

    @Test
    fun anAppThatFailedWithThePhoneOpenIsLeftToThePerson() = runTest {
        val f = home()
        f.event(HostState.Failed("no picture", PaneFailure.NO_FRAME))
        runCurrent()
        val failed = f.slot()
        f.send(AppPaneIntent.PhoneOpened(settled = false), AppPaneIntent.PhoneOpened(settled = true))
        runCurrent()
        assertEquals(failed.generation, f.slot().generation)
    }

    @Test
    fun lockingAgainAndAgainNeitherRestartsTheAppNorCountsAsClosing() = runTest {
        val f = home()
        f.runs()
        runCurrent()
        val running = f.slot()
        repeat(5) {
            f.phoneLocked = true
            f.outOfSight()
            runCurrent()
            assertEquals("not started behind the lock", running.generation, f.slot().generation)
            f.phoneLocked = false
            f.send(AppPaneIntent.PhoneOpened(settled = false))
            f.runs() // it comes back into sight
            f.send(AppPaneIntent.PhoneOpened(settled = true))
            runCurrent()
        }
        assertEquals("the same app the whole time", running.generation, f.slot().generation)
        assertEquals(PaneState.INTERACTIVE, f.slot().state)
    }

    @Test
    fun anAppThatIsReallyGoneAfterTheLockIsStartedAgainOnce() = runTest {
        val f = home()
        f.runs()
        runCurrent()
        val running = f.slot()
        f.phoneLocked = true
        f.outOfSight()
        f.phoneLocked = false
        runCurrent()
        // Handled after the unlock, so it counts as leaving: the ordinary relaunch.
        assertTrue(f.slot().generation > running.generation)

        f.runs()
        runCurrent()
        val again = f.slot()
        f.phoneLocked = true
        f.outOfSight()
        runCurrent()
        f.phoneLocked = false
        f.send(AppPaneIntent.PhoneOpened(settled = false))
        runCurrent()
        assertEquals("it gets a moment to come back", again.generation, f.slot().generation)
        f.send(AppPaneIntent.PhoneOpened(settled = true), AppPaneIntent.PhoneOpened(settled = true))
        runCurrent()
        assertEquals("one new attempt", again.generation + 1, f.slot().generation)
    }

    @Test
    fun theCarSaysToUnlockThePhoneInsteadOfShowingADeadApp() = runTest {
        val f = home()
        f.runs()
        runCurrent()
        val render = AppPanePresenter.render(pane, pkg, "Music", f.state.appContext(onPhone = false), interactive = true)
        val car = WindowSituation(ModeState.On("1", emptySet()), onPhone = false)
        assertNull(WindowCovers.of(render, car))
        val locked = WindowCovers.of(render, car.copy(lock = PhoneLock.LOCKED))!!
        assertEquals(R.string.window_phone_locked, locked.message)
        assertNull("it comes back by itself", locked.action)
        assertEquals(
            R.string.window_phone_asleep,
            WindowCovers.of(render, car.copy(lock = PhoneLock.ASLEEP))!!.message,
        )
        assertEquals(
            "before the failure the lock caused",
            R.string.window_phone_locked,
            WindowCovers.of(render.copy(failed = true), car.copy(lock = PhoneLock.LOCKED))!!.message,
        )
        assertNull("nobody sees it on the phone", WindowCovers.of(render, car.copy(lock = PhoneLock.LOCKED, onPhone = true)))
    }

    @Test
    fun aPressOnTheCarThatTheLockStopsIsAnswered() = runTest {
        val f = home()
        f.connectCar()
        f.sendOnCar(AppPaneIntent.PhoneLocked)
        runCurrent()
        assertEquals(NoticeKind.REJECTED_REQUEST, f.onCar.notice!!.kind)
        assertTrue(f.onCar.notice!!.detail!!.startsWith("Unlock your phone"))
    }

    @Test
    fun theLockIsFollowedWithoutPollingAPhoneThatStaysLocked() = runTest {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var now = PhoneLock.OPEN
        var looks = 0
        val watch = PhoneLockWatch({ looks++; now }, changes)
        watch.start(backgroundScope)
        runCurrent()
        assertEquals(PhoneLock.OPEN, watch.state.value)

        now = PhoneLock.ASLEEP
        assertTrue("known at once, before any broadcast", watch.hidesApps())
        changes.emit(Unit)
        runCurrent()
        assertEquals(PhoneLock.ASLEEP, watch.state.value)
        now = PhoneLock.LOCKED // the lock follows the dark screen
        advanceTimeBy(1_001)
        assertEquals(PhoneLock.LOCKED, watch.state.value)
        advanceTimeBy(60_000)
        val after = looks
        advanceTimeBy(60 * 60_000L)
        assertEquals("nothing polls for an hour", after, looks)

        changes.emit(Unit) // unlocked, a moment before the lock says so
        advanceTimeBy(500)
        now = PhoneLock.OPEN
        advanceTimeBy(600)
        assertEquals(PhoneLock.OPEN, watch.state.value)
    }

    @Test
    fun windowsAreRepairedAtOnceAndAgainOnceSettledUnlessItLocksInBetween() = runTest {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var now = PhoneLock.LOCKED
        val watch = PhoneLockWatch({ now }, changes)
        val sent = mutableListOf<AppPaneIntent>()
        watch.start(backgroundScope)
        runCurrent()
        backgroundScope.launch { watch.repairWindows { sent += it } }
        runCurrent()
        assertEquals(emptyList<AppPaneIntent>(), sent)
        now = PhoneLock.OPEN
        changes.emit(Unit)
        runCurrent()
        assertEquals(listOf<AppPaneIntent>(AppPaneIntent.PhoneOpened(false)), sent)
        now = PhoneLock.LOCKED
        changes.emit(Unit)
        advanceTimeBy(5_000)
        assertEquals("locked again before it settled", 1, sent.size)
        now = PhoneLock.OPEN
        changes.emit(Unit)
        advanceTimeBy(PhoneLockWatch.SETTLE_MS + 1)
        assertEquals(AppPaneIntent.PhoneOpened(true), sent.last())
        assertEquals(3, sent.size)
    }
}
