// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.ParkBasis
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPanesTest {
    private val clock = PaneId("p1")
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")

    private fun TestScope.home(on: Boolean = true): HomeFixture {
        val f = HomeFixture(this, installed = setOf("com.example.music", "com.example.maps"), appWindowsOn = on)
        f.controller.start()
        f.send(AppPaneIntent.Mode(on))
        runCurrent()
        return f
    }

    private fun HomeFixture.slot(pane: PaneId = clock): AppPaneSlot = state.appPanes.getValue(pane)

    private fun HomeFixture.event(state: HostState, slot: AppPaneSlot = slot()) {
        send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, state)))
    }

    private fun HomeFixture.lastRequestId(): String = "r1"

    @Test
    fun appPaneEventsDriveCoresPaneRuntimeAndTheEditOutcomeResolvesToAppeared() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val slot = f.slot()
        assertEquals(PaneState.REQUESTED, slot.state)
        val editor = f.controller.editor!!
        assertTrue(editor.outcome(f.lastRequestId()) is EditOutcome.Pending)

        f.event(HostState.Requested)
        f.event(HostState.Attached(7))
        runCurrent()
        assertEquals(PaneState.ATTACHED, f.slot().state)
        f.event(HostState.FrameSeen(7))
        runCurrent()
        assertEquals(PaneState.VISIBLE, f.slot().state)
        assertTrue("a frame alone is not the app", editor.outcome(f.lastRequestId()) is EditOutcome.Pending)
        f.event(HostState.AppConfirmed(7, "com.example.music/.Main"))
        f.event(HostState.Interactive(7, "com.example.music/.Main"))
        runCurrent()
        assertEquals(PaneState.INTERACTIVE, f.slot().state)
        assertEquals(EditOutcome.AllAppeared(f.lastRequestId(), setOf(clock)), editor.outcome(f.lastRequestId()))
        assertNotEquals(NoticeKind.PANE_FAILED, f.state.notice?.kind)
    }

    @Test
    fun aClosedAppGoesOnUntilUndoHasGoneAndOneAppRunsOnceInAllSets() = runTest {
        val f = home()
        val maps = PaneContent.App("com.example.maps", HostingMode.EMBEDDED, "Maps")
        f.send(EditIntent.NewSet(maps), EditIntent.NewSet(music))
        runCurrent()
        val id = f.state.document!!.paneIdFor(music)
        val running = f.slot(id)
        f.event(HostState.Interactive(7, "com.example.music/.Main"), running)
        f.send(EditIntent.VisitSet(f.state.document!!.lastSet!!.id))
        runCurrent()
        assertEquals("out of sight in another set it is the same attempt", running.generation, f.slot(id).generation)
        assertNull("going somewhere is nothing to take back", f.state.offer)

        f.send(EditIntent.CloseApp(id))
        runCurrent()
        assertTrue(f.state.document!!.openPanes.none { it.id == id })
        assertEquals("closed, but still running", running.generation, f.controller.apps.value[running.number])
        f.send(EditIntent.TakeBack(f.state.offer!!))
        runCurrent()
        assertEquals("Undo brings back the very same one", running.number to running.generation, f.slot(id).let { it.number to it.generation })
        assertNull(f.state.offer)

        f.send(EditIntent.CloseApp(id))
        runCurrent()
        advanceTimeBy(HomeController.UNDO_MILLIS + 1)
        runCurrent()
        assertNull("its time is up", f.state.offer)
        assertFalse("and now the app is closed", running.number in f.controller.apps.value)
    }

    @Test
    fun theWrongAppOnTopFailsThePaneAndTheNoticeOffersRetryAndRestore() = runTest {
        val f = home()
        val before = f.state.document!!.layout.content(clock)
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        f.event(HostState.FrameSeen(3))
        f.event(HostState.AppConfirmed(3, "com.other.launcher/.Home"))
        runCurrent()
        assertEquals(PaneState.FAILED, f.slot().state)
        val notice = f.state.notice!!
        assertEquals(NoticeKind.PANE_FAILED, notice.kind)
        assertEquals("Music", notice.subject)
        val recovery = notice.recovery!!
        assertEquals(clock, recovery.pane)
        assertTrue(recovery.canRestore)

        // Retry: the same content, a new attempt; the outcome waits again.
        val firstGeneration = f.slot().generation
        f.send(AppPaneIntent.Retry(recovery.requestId, clock))
        runCurrent()
        assertTrue(f.slot().generation > firstGeneration)
        assertEquals(PaneState.REQUESTED, f.slot().state)
        assertTrue(f.controller.editor!!.outcome(recovery.requestId) is EditOutcome.Pending)

        // It fails again, and Restore puts the screen back as it was before the change, through the editor.
        f.event(HostState.Failed("the app closed"))
        runCurrent()
        f.send(AppPaneIntent.Restore(recovery.requestId))
        runCurrent()
        assertEquals(before, f.state.document!!.layout.content(clock))
        assertEquals(NoticeKind.RESTORED, f.state.notice!!.kind)
        assertTrue(f.state.appPanes.isEmpty())
    }

    @Test
    fun eventsFromAReplacedGenerationAreIgnored() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val old = f.slot()
        // The pane is replaced by another app: a new generation.
        f.send(EditIntent.ChooseContent(clock, music.copy(packageName = "com.example.maps", label = "Maps")))
        runCurrent()
        assertNotEquals(old.generation, f.slot().generation)
        f.event(HostState.Failed("late failure"), slot = old)
        runCurrent()
        assertEquals(PaneState.REQUESTED, f.slot().state)
    }

    @Test
    fun withAppWindowsOffAnAppPaneIsRefusedWithHowToTurnItOn() = runTest {
        val f = home(on = false)
        val before = f.state.document
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        assertEquals(before, f.state.document)
        assertEquals(NoticeKind.REJECTED_CAPABILITY, f.state.notice!!.kind)
        assertEquals("Music needs App windows", f.state.notice!!.detail)
        // A shortcut still works, and other hosting kinds say they are not built.
        assertTrue(
            AppCapabilityCheckProbe.verdict(on = false, PaneContent.App("com.example.music", HostingMode.SHORTCUT)),
        )
        assertFalse(
            AppCapabilityCheckProbe.verdict(on = true, PaneContent.App("com.example.music", HostingMode.SYSTEM_SPLIT)),
        )
        assertFalse(
            AppCapabilityCheckProbe.verdict(on = true, PaneContent.App("com.not.installed", HostingMode.EMBEDDED)),
        )
    }

    @Test
    fun touchesMoveFocusAndBackGoesToTheFocusedAppPaneFirstHomeClearsIt() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val slot = f.slot()
        // Not interactive yet: a touch does not take focus.
        f.send(SurfaceIntent.AppPaneTouched(clock))
        runCurrent()
        assertNull(f.state.focusedApp)
        f.event(HostState.FrameSeen(3))
        f.event(HostState.AppConfirmed(3, "com.example.music/.Main"))
        f.send(SurfaceIntent.AppPaneTouched(clock))
        runCurrent()
        assertEquals(clock, f.state.focusedApp)
        // Item 4: one focus request per gesture, from one path: `:windows`' pane view sends it with the touch-down;
        // Home only records where focus is (a second request from here doubled every focus move in the companion).
        assertEquals(emptyList<String>(), f.appCalls)

        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals(listOf("back ${slot.number}"), f.appCalls)

        // A sheet over the app is closed first.
        f.send(ShellIntent.OpenSheet(dev.quantumbagel.autobahn.home.Sheet.HomeMenu), ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)
        assertEquals(1, f.appCalls.size)

        // From another set Back must not reach it. In its own set again, it is still the one that was touched last.
        val own = f.state.document!!.sets.current
        f.send(EditIntent.NewSet(PaneContent.App("com.example.maps", HostingMode.EMBEDDED, "Maps")), ShellIntent.Back)
        runCurrent()
        assertNull(f.state.focusedApp)
        assertEquals(1, f.appCalls.size)
        f.send(EditIntent.VisitSet(own))
        runCurrent()
        assertEquals(clock, f.state.focusedApp)

        // Home always returns to Home: focus is cleared and Back no longer goes to the app.
        f.send(SurfaceIntent.RailTapped(RailItem.Home), ShellIntent.Back)
        runCurrent()
        assertNull(f.state.focusedApp)
        assertEquals(1, f.appCalls.size)
    }

    @Test
    fun aSettlingPaneStaysInteractiveForTheRuntimeAndIsNotCovered() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        f.event(HostState.FrameSeen(3))
        f.event(HostState.AppConfirmed(3, "com.example.music/.Main"))
        f.event(HostState.Interactive(3, "com.example.music/.Main"))
        runCurrent()
        val before = f.slot()
        assertEquals(PaneState.INTERACTIVE, before.state)
        f.event(HostState.Settling(3, "com.example.music/.Main"))
        runCurrent()
        assertEquals(PaneState.INTERACTIVE, f.slot().state)
        assertEquals("the same attempt: the app is not started again", before.generation, f.slot().generation)
        assertNull(f.slot().covered)
    }

    @Test
    fun aHostedAppCanBePlacedAndOperatedInEveryDrivingState() = runTest {
        assertTrue(AppPanePresenter.interactionAllowed(DrivingDecision.OffTrip))
        assertTrue(AppPanePresenter.interactionAllowed(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)))
        assertTrue(AppPanePresenter.interactionAllowed(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)))
        assertTrue(AppPanePresenter.interactionAllowed(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA)))

        // End to end: a car connects with no Park evidence, and Home still places the app and lets it be operated.
        val f = home()
        assertTrue(f.state.appInteraction)
        f.localMonitor.onLink(LinkEvent.LinkUp("car-1"))
        runCurrent()
        assertTrue(f.state.drive.restricted)
        assertTrue(f.state.appInteraction)
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val render =
            AppPanePresenter.render(clock, music.packageName, "Music", f.state.appContext(onPhone = true), true)
        assertEquals(f.slot().number, render.number)
        assertEquals(AppPaneShow.LIVE, render.show)
        assertTrue(render.interactionAllowed)
    }

    private fun fakeSlot() = AppPaneSlot(clock, 1, 1, music, PaneState.INTERACTIVE, null)

    @Test
    fun howAnAppPaneIsDrawnInEachHostAndMode() {
        val slots = mapOf(clock to fakeSlot())
        fun show(ctx: AppPaneContext, interactive: Boolean = true) =
            AppPanePresenter.render(clock, music.packageName, "Music", ctx, interactive)

        val phone = AppPaneContext(slots, modeOn = true, interactionAllowed = true, liveHere = true, onPhone = true)
        assertEquals(AppPaneShow.LIVE, show(phone).show)
        assertTrue(show(phone).interactionAllowed)
        assertEquals(1, show(phone).number)

        // Mode off: the library's placeholder, with "Open on this phone instead" only on the phone.
        val off = show(phone.copy(modeOn = false))
        assertEquals(AppPaneShow.OFF, off.show)
        assertTrue(off.offerOpenOnPhone)
        assertFalse(off.interactionAllowed)
        assertFalse(show(phone.copy(modeOn = false, onPhone = false)).offerOpenOnPhone)

        // Never two live copies: the phone says the app is on the car; the preview is static.
        assertEquals(AppPaneShow.ELSEWHERE, show(phone.copy(liveHere = false)).show)
        assertEquals(AppPaneShow.PREVIEW, show(phone, interactive = false).show)
        assertEquals(AppPaneShow.STARTING, show(phone.copy(slots = emptyMap())).show)
    }

    @Test
    fun retainedAndNewPhonePanesNameTheSameReceiverWithoutStealingTheApp() {
        for (destination in listOf("Simulator", "Car")) {
            val phone = AppPaneContext(mapOf(clock to fakeSlot()), modeOn = true, elsewhereLabel = destination)
            fun render(bound: Boolean, ctx: AppPaneContext = phone, interactive: Boolean = true) =
                AppPanePresenter.render(clock, music.packageName, "Music", ctx, interactive, boundHere = bound)

            assertEquals(AppPaneShow.LIVE, render(true).show)
            assertEquals(AppPaneShow.ELSEWHERE, render(false).show)
            assertEquals(destination, render(true).elsewhereLabel)
            assertEquals(destination, render(false).elsewhereLabel)
            assertEquals(null, render(false, interactive = false).elsewhereLabel)
            assertEquals(null, render(true, phone.copy(liveHere = true)).elsewhereLabel)
        }
    }

    @Test
    fun pickerRowsSayWhatChoosingTheAppWillDoInTheCurrentMode() {
        val apps = listOf(LaunchableApp("b.maps", "maps"), LaunchableApp("a.clock", "Clock"))
        val on = AppPicker.rows(apps, modeOn = true)
        assertEquals(listOf("Clock", "maps"), on.map { it.app.label })
        assertTrue(on.all { it.action == AppRowAction.RUNS_IN_PANE })
        assertTrue(AppPicker.rows(apps, modeOn = false).all { it.action == AppRowAction.NEEDS_APP_WINDOWS })
    }

    @Test
    fun whenTheModeComesBackFailedPanesGetANewAttempt() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        f.event(HostState.Failed("App windows were turned off"))
        f.send(AppPaneIntent.Mode(false))
        runCurrent()
        val failed = f.slot()
        assertEquals(PaneState.FAILED, failed.state)
        f.send(AppPaneIntent.Mode(true))
        runCurrent()
        assertTrue(f.slot().generation > failed.generation)
        assertEquals(PaneState.REQUESTED, f.slot().state)
    }

    @Test
    fun anAppThatLeavesItsPaneIsRelaunchedThenStoppedAfterThreeLeaves() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        repeat(3) { i ->
            val s = f.slot()
            f.event(HostState.FrameSeen(3), s)
            f.event(HostState.AppConfirmed(3, "com.example.music/.Main"), s)
            f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null)))
            runCurrent()
            if (i < 2) assertTrue("relaunched as a new attempt", f.slot().generation > s.generation)
        }
        assertEquals(PaneState.FAILED, f.slot().state)
    }

    @Test
    fun anAppThatIsGoneIsRelaunchedAndNeverShownAsCovered() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val s = f.slot()
        f.event(HostState.FrameSeen(3), s)
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null, AppLeftReason.CLOSED)))
        runCurrent()
        assertTrue("relaunched as a new attempt", f.slot().generation > s.generation)
        assertNull(f.slot().covered)
    }

    @Test
    fun anAppCoveredByItsOwnOrAnotherScreenKeepsItsAttemptAndOffersBack() =
        coveredKeepsTheAttempt(AppLeftReason.COVERED)

    @Test
    fun anAppCoveredByADeniedSurfaceKeepsItsAttemptAndOffersBack() =
        coveredKeepsTheAttempt(AppLeftReason.DENIED_SURFACE)

    private fun coveredKeepsTheAttempt(reason: AppLeftReason) = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val s = f.slot()
        f.event(HostState.FrameSeen(3), s)
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        runCurrent()
        // Several covers in a row (like Clock's banner opening Settings again and again) never restart the app.
        repeat(4) {
            f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, "com.android.settings/.X", reason)))
            runCurrent()
            assertEquals("same attempt", s.generation, f.slot().generation)
            assertNotEquals(PaneState.FAILED, f.slot().state)
            assertEquals(reason, f.slot().covered)
        }
        val render = AppPanePresenter.render(
            clock, "com.example.music", "Music",
            AppPaneContext(f.state.appPanes, modeOn = true, liveHere = true), interactive = true,
        )
        assertEquals(reason, render.covered)

        f.send(SurfaceIntent.AppPaneButton(clock, AppPaneAction.BACK))
        runCurrent()
        assertEquals(listOf("back ${s.number}"), f.appCalls)

        // Back returned to the app: `:windows` reports it interactive again in the same generation.
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        runCurrent()
        assertEquals(s.generation, f.slot().generation)
        assertNull(f.slot().covered)
    }

    @Test
    fun aCoverReportedForAnOldAttemptIsIgnored() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val old = f.slot()
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(old.number, old.generation - 1, null, AppLeftReason.COVERED)))
        runCurrent()
        assertNull(f.slot().covered)
    }

    @Test
    fun aHostThatLetsGoOfAPaneStillOnScreenLeavesANewAttemptForTheNextHost() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val phone = f.slot()
        f.event(HostState.Closed, phone)
        runCurrent()
        assertTrue(f.slot().generation > phone.generation)
        assertEquals(PaneState.REQUESTED, f.slot().state)
        // A pane that was removed is not brought back by its late Closed.
        f.send(EditIntent.ChooseContent(clock, PaneContent.Empty))
        runCurrent()
        val gone = f.state.appPanes[clock]
        assertNull(gone)
    }

    @Test
    fun theCarPictureTakesThePaneOverWithTheSameGenerationAndThePhoneKeepsItsViewBound() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        fun shows(onPhone: Boolean, bound: Boolean = false) = AppPanePresenter.render(
            clock, music.packageName, "Music", (if (onPhone) f.state else f.onCar).appContext(onPhone), true, boundHere = bound,
        ).show

        val generation = f.slot().generation
        assertEquals(AppPaneShow.LIVE, shows(onPhone = true))

        // The car picture appears: it binds the same generation (`:windows` hands the running app over).
        f.connectCar()
        runCurrent()
        assertEquals(generation, f.slot().generation)
        assertEquals(f.slot().number to generation, f.onCar.appPanes.getValue(clock).let { it.number to it.generation })
        assertEquals(AppPaneShow.LIVE, shows(onPhone = false))
        // The phone view that already showed it stays bound (so the pane is never closed between hosts) ...
        assertEquals(AppPaneShow.LIVE, shows(onPhone = true, bound = true))
        // ... and a phone view that did not show it does not bind (it would pull the app back from the car).
        assertEquals(AppPaneShow.ELSEWHERE, shows(onPhone = true, bound = false))

        // The car goes away: the phone shows it again, still the same attempt.
        f.disconnectCar()
        runCurrent()
        assertEquals(generation, f.slot().generation)
        assertEquals(AppPaneShow.LIVE, shows(onPhone = true))
    }

    @Test
    fun aRetryNoticeFromWindowsIsSaidOnceAndAFailedPaneCarriesItsTypedReason() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val slot = f.slot()
        f.send(
            AppPaneIntent.Notice(
                dev.quantumbagel.autobahn.windows.pane.PaneNotice.Retrying(
                    slot.number, slot.generation, dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_ATTACHED,
                    "the companion did not make the pane's display within 5 s",
                ),
            ),
        )
        runCurrent()
        assertEquals(NoticeKind.PANE_RETRYING, f.state.notice!!.kind)
        assertEquals("Music", f.state.notice!!.subject)

        f.event(
            HostState.Failed(
                "${music.packageName} didn't get a display within 5 s",
                dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_ATTACHED
            )
        )
        runCurrent()
        assertEquals(dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_ATTACHED, f.slot().failure)
        val n = f.state.notice!!
        assertEquals(NoticeKind.PANE_FAILED, n.kind)
        assertEquals(dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_ATTACHED, n.recovery!!.failure)
        assertEquals("it is read out, so the app has its name", "Music didn't get a display within 5 s", n.detail)
        assertEquals(clock, n.recovery!!.pane)
    }

    /** What is out of sight behind the lock comes back with it. What goes on there can also really end there. */
    @Test
    fun behindTheLockOnlyTheWindowsThatStopAreWaitedFor() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        f.connectCar()
        runCurrent()
        fun leaves() {
            val s = f.slot()
            f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
            f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null, AppLeftReason.CLOSED)))
            runCurrent()
        }
        f.phoneLocked = true
        val first = f.slot().generation
        leaves()
        assertEquals("nothing is started behind the lock", first, f.slot().generation)
        f.carGoesOn = true
        f.send(AppPaneIntent.PhoneOpened(settled = true, onCarOnly = true))
        runCurrent()
        assertTrue("the car's windows go on now", f.slot().generation > first)
        val second = f.slot().generation
        leaves()
        assertTrue("an app that ended there is opened again", f.slot().generation > second)

        // The phone's own windows stop as ever, and wait for the phone.
        f.disconnectCar()
        runCurrent()
        val third = f.slot().generation
        leaves()
        f.send(AppPaneIntent.PhoneOpened(settled = true, onCarOnly = true))
        runCurrent()
        assertEquals(third, f.slot().generation)
    }

    @Test
    fun aWindowOnTheCarSaysWhatTheLockHoldsBackThere() {
        val render = AppPanePresenter.render(
            clock, music.packageName, "Music", AppPaneContext(mapOf(clock to fakeSlot()), modeOn = true, liveHere = true), true,
        )
        val on = dev.quantumbagel.autobahn.windows.ModeState.On("1", emptySet())
        fun says(r: AppPaneRender, goesOn: Boolean, afterUnlock: Boolean = false) = WindowCovers.of(
            r, WindowSituation(
                on, lock = if (goesOn) PhoneLock.OPEN else PhoneLock.LOCKED, onPhone = false, phone = PhoneLock.LOCKED, afterUnlock = afterUnlock,
            ),
        )
        assertEquals(R.string.window_phone_locked, says(render, goesOn = false)!!.message)
        assertNull(says(render, goesOn = false)!!.detail)
        assertEquals(R.string.window_phone_locked_then, says(render, goesOn = false, afterUnlock = true)!!.detail)
        assertNull("the app itself", says(render, goesOn = true))

        // Settings or a question for a permission, and an app that forbids being shown, are for the phone. It is locked,
        // so nothing is offered to be opened there.
        for (r in listOf(
            render.copy(covered = AppLeftReason.DENIED_SURFACE), render.copy(protected = true),
            render.copy(failure = PaneFailure.ASKS_FIRST), render.copy(failure = PaneFailure.PROTECTED),
        )) with(says(r, goesOn = true)!!) {
            assertEquals(R.string.window_phone_locked, message)
            assertNull(action)
        }
        assertNull("another screen of an app is no secret", says(render.copy(covered = AppLeftReason.COVERED), goesOn = true))
    }
}

/** The capability check on its own, with the fixture's installed app. */
private object AppCapabilityCheckProbe {
    fun verdict(on: Boolean, content: PaneContent): Boolean =
        dev.quantumbagel.autobahn.home.AppCapabilityCheck(
            dev.quantumbagel.autobahn.core.importer.InstalledApps { it == "com.example.music" },
            dev.quantumbagel.autobahn.home.FakeMessages,
        ) { on }.check(content) == dev.quantumbagel.autobahn.core.edit.CapabilityVerdict.Supported
}
