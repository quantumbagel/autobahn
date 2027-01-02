// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.panes

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.screen.paneIdFor
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.AppCategory
import dev.quantumbagel.autobahn.home.AppList
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
    private val music = PaneContent.App("com.example.music", "Music")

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
    fun memoryPressureIsSeenBeforeAnyAppIsParkedAndDoesNotBounce() = runTest {
        val open = MutableStateFlow(false)
        var low = true
        val io = StandardTestDispatcher(testScheduler)
        val kept = KeptApps(open, { low }, io, lowRam = false, everyMs = 100)
        backgroundScope.launch { kept.watch() }
        runCurrent()
        assertFalse(kept.limited.value)
        open.value = true
        runCurrent()
        assertTrue(kept.limited.value)
        low = false
        advanceTimeBy(101)
        assertTrue(kept.limited.value)
        kept.onTrim(KeptApps.RUNNING_LOW)
        advanceTimeBy(101)
        assertTrue(kept.limited.value)
        advanceTimeBy(101)
        assertFalse(kept.limited.value)
        assertTrue(KeptApps(open, { false }, io, lowRam = true).limited.value)
        assertTrue(KeptApps.isSmall(lowRam = false, totalBytes = 3L shl 30))
        assertFalse(KeptApps.isSmall(lowRam = false, totalBytes = 3_700_000_000))
    }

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
    }

    @Test
    fun switchingSetsPausesGamesButLeavesMusicAloneUnlessYouAsk() = runTest {
        val game = "com.example.game"
        val player = music.packageName
        val f = HomeFixture(this, installed = setOf(game, player), appWindowsOn = true)
        f.controller.start()
        f.send(AppPaneIntent.Mode(true))
        val apps = listOf(LaunchableApp(game, "Game", AppCategory.GAMES), LaunchableApp(player, "Music", AppCategory.AUDIO))
        val movie = LaunchableApp("com.example.video", "Movie", AppCategory.VIDEO)
        assertEquals("a video player can start before or after opening its window", setOf(game), pauseWhenHidden(apps + movie, emptyMap()))
        assertEquals(setOf(game, movie.packageName), pauseWhenHidden(apps + movie, mapOf(movie.packageName to AppProfile(pauseWhenHidden = true))))
        val other = LaunchableApp("com.example.other", "Other", AppList.categoryOf(-1))
        val stored = mutableMapOf<String, String>()
        fun prefs() = DisplayPreferences(stored.toMap()) { key, value -> if (value == null) stored.remove(key) else stored[key] = value }
        fun paused() = prefs().let { pauseWhenHidden(apps + movie + other, it.profiles.value, it.pausedCategories.value) }
        assertEquals(setOf(game), paused())
        // Overrides can match today's default. Changing a category later still leaves them alone.
        prefs().updateProfile(game) { it.copy(pauseWhenHidden = true) }
        prefs().updateProfile(player) { it.copy(pauseWhenHidden = false) }
        prefs().pauseCategory(AppCategory.GAMES, false)
        prefs().pauseCategory(AppCategory.AUDIO, true)
        prefs().pauseCategory(AppCategory.OTHER, true)
        assertEquals(setOf(game, other.packageName), paused())
        prefs().updateProfile(game) { it.copy(pauseWhenHidden = null) }
        prefs().updateProfile(player) { it.copy(pauseWhenHidden = null) }
        assertEquals(setOf(player, other.packageName), paused())
        prefs().pauseCategory(AppCategory.VIDEO, true)
        assertEquals(setOf(player, other.packageName, movie.packageName), paused())
        val usual = pauseWhenHidden(apps, emptyMap())
        val changed = pauseWhenHidden(apps, mapOf(game to AppProfile(pauseWhenHidden = false), player to AppProfile(pauseWhenHidden = true)))
        fun now() = PlaybackWindows.of(f.state, f.onCar, phoneShown = true, carShown = f.car != null)
        f.send(EditIntent.NewSet(PaneContent.App(game)), EditIntent.NewSet(music))
        runCurrent()
        val playing = now()
        f.send(EditIntent.VisitSet(f.state.document!!.lastSet!!.id))
        runCurrent()
        val gaming = now()
        assertTrue(gaming.pausedSince(playing, usual).isEmpty())
        assertEquals(setOf(game), playing.pausedSince(gaming, usual))
        assertEquals(setOf(player), gaming.pausedSince(playing, changed))
        assertEquals("apply a new rule to an already hidden player", setOf(player), gaming.pausedSince(gaming, changed, usual))
        assertTrue("never pause a visible player", playing.pausedSince(playing, changed, usual).isEmpty())
        assertTrue(playing.pausedSince(gaming, changed).isEmpty())
        f.connectCar()
        runCurrent()
        assertTrue("still visible on the car", now().pausedSince(gaming, usual).isEmpty())
        f.disconnectCar()
        f.send(EditIntent.CloseApp(f.state.document!!.paneIdFor(music)))
        runCurrent()
        assertEquals("Close also targets a background player", setOf(player), now().pausedSince(gaming, usual))
    }

    @Test
    fun aClosedAppGoesOnUntilUndoHasGoneAndOneAppRunsOnceInAllSets() = runTest {
        val f = home()
        val maps = PaneContent.App("com.example.maps", "Maps")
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
    fun theWrongAppOnTopFailsThePaneWhichIsTriedAgainInItsWindow() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        f.event(HostState.FrameSeen(3))
        f.event(HostState.AppConfirmed(3, "com.other.launcher/.Home"))
        runCurrent()
        assertEquals(PaneState.FAILED, f.slot().state)
        val says = WindowCovers.of(
            AppPanePresenter.render(clock, music.packageName, "Music", f.state.appContext(onPhone = true), boundHere = true),
            WindowSituation(ModeState.On("test", emptySet())),
        )!!
        assertEquals(listOf(R.string.window_failed, CoverAction.TRY_AGAIN), listOf(says.message, says.action))

        // Retry: the same content, a new attempt.
        val firstGeneration = f.slot().generation
        f.send(SurfaceIntent.AppPaneButton(clock, AppPaneAction.RETRY))
        runCurrent()
        assertTrue(f.slot().generation > firstGeneration)
        assertEquals(PaneState.REQUESTED, f.slot().state)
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
        assertFalse(AppCapabilityCheckProbe.verdict(on = false, music))
        assertTrue(AppCapabilityCheckProbe.verdict(on = true, music))
        assertFalse(AppCapabilityCheckProbe.verdict(on = true, PaneContent.App("com.not.installed")))
    }

    @Test
    fun backReachesTheSelectedAppAndOnlyAnActualExitRemovesItsWindow() = runTest {
        val f = home()
        f.send(EditIntent.NewSet(music))
        runCurrent()
        val baseline = f.state.document!!.layout
        val own = f.slot(baseline.ids.single())
        f.event(HostState.FrameSeen(3), own)
        f.event(HostState.AppConfirmed(3, "com.example.music/.Main"), own)
        f.send(SurfaceIntent.AppPaneTouched(own.pane), ShellIntent.OpenApp("com.example.maps", "Maps"))
        runCurrent()
        assertNull("Back can't go to the old focus", f.state.backApp)
        val map = f.slot(f.state.document!!.layout.panes.single { it.content == PaneContent.App("com.example.maps", "Maps") }.id)
        f.event(HostState.FrameSeen(4), map)
        f.event(HostState.AppConfirmed(4, "com.example.maps/.Main"), map)
        f.send(SurfaceIntent.AppPaneTouched(map.pane), ShellIntent.Back)
        runCurrent()
        assertEquals(listOf("back ${map.number}"), f.appCalls)
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(map.number, map.generation - 1, null)))
        runCurrent()
        assertEquals(2, f.state.document!!.layout.ids.size)
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(map.number, map.generation, null)))
        runCurrent()
        assertEquals(baseline, f.state.document!!.layout)
        assertEquals(own.pane, f.state.backApp?.pane)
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
        // One focus request per gesture, from one path: `:windows`' pane view sends it with the touch-down;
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
        f.send(EditIntent.NewSet(PaneContent.App("com.example.maps", "Maps")))
        runCurrent()
        assertNull(f.state.focusedApp)
        assertEquals(1, f.appCalls.size)
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals("Back returns to the set without sending a key into it", own, f.state.document!!.sets.current)
        assertEquals(1, f.appCalls.size)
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
        // A car connects with no Park evidence, and Home still places the app and lets it be operated.
        val f = home()
        f.localMonitor.onLink(LinkEvent.LinkUp("car-1"))
        runCurrent()
        assertTrue(f.localMonitor.decision.value.restricted)
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val render =
            AppPanePresenter.render(clock, music.packageName, "Music", f.state.appContext(onPhone = true))
        assertEquals(f.slot().number, render.number)
        assertEquals(AppPaneShow.LIVE, render.show)
    }

    private fun fakeSlot() = AppPaneSlot(clock, 1, 1, music, PaneState.INTERACTIVE, null)

    @Test
    fun howAnAppPaneIsDrawnInEachHostAndMode() {
        val slots = mapOf(clock to fakeSlot())
        fun show(ctx: AppPaneContext) = AppPanePresenter.render(clock, music.packageName, "Music", ctx)

        val phone = AppPaneContext(slots, modeOn = true, liveHere = true, onPhone = true)
        assertEquals(AppPaneShow.LIVE, show(phone).show)
        assertEquals(1, show(phone).number)

        // Mode off: the library's placeholder, with "Open on this phone instead" only on the phone.
        val off = show(phone.copy(modeOn = false))
        assertEquals(AppPaneShow.OFF, off.show)
        assertTrue(off.offerOpenOnPhone)
        assertFalse(show(phone.copy(modeOn = false, onPhone = false)).offerOpenOnPhone)

        // Never two live copies: the phone says the app is on the car.
        assertEquals(AppPaneShow.ELSEWHERE, show(phone.copy(liveHere = false)).show)
        assertEquals(AppPaneShow.STARTING, show(phone.copy(slots = emptyMap())).show)
    }

    @Test
    fun retainedAndNewPhonePanesNameTheSameReceiverWithoutStealingTheApp() {
        for (destination in listOf("Simulator", "Car")) {
            val phone = AppPaneContext(mapOf(clock to fakeSlot()), modeOn = true, elsewhereLabel = destination)
            fun render(bound: Boolean, ctx: AppPaneContext = phone) =
                AppPanePresenter.render(clock, music.packageName, "Music", ctx, boundHere = bound)

            assertEquals(AppPaneShow.LIVE, render(true).show)
            assertFalse("the retained phone view can't take the keyboard", render(true).interactiveHere)
            assertEquals(AppPaneShow.ELSEWHERE, render(false).show)
            assertEquals(destination, render(true).elsewhereLabel)
            assertEquals(destination, render(false).elsewhereLabel)
            assertEquals(null, render(true, phone.copy(liveHere = true)).elsewhereLabel)
            assertTrue("the keyboard comes back with the app", render(true, phone.copy(liveHere = true)).interactiveHere)
        }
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

    /** Heard only after the phone woke, it must not pass for an app that closed: that one is started again and loses its place. */
    @Test
    fun anAppThePhoneHidesIsNotStartedAgain() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val s = f.slot()
        f.event(HostState.FrameSeen(3), s)
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null, AppLeftReason.PHONE_HIDES)))
        runCurrent()
        assertEquals(PaneState.INTERACTIVE to s.generation, f.slot().state to f.slot().generation)
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        f.send(AppPaneIntent.PhoneOpened(settled = true))
        runCurrent()
        assertEquals("it came back by itself", s.generation, f.slot().generation)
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
            AppPaneContext(f.state.appPanes, modeOn = true, liveHere = true),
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

    /** A map that asks for the position once somebody wants it: the question can't be answered in the window. */
    @Test
    fun whatAnAppAsksInItsWindowIsAnsweredOnThePhoneAndTheWindowWaitsForThat() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val s = f.slot()
        f.event(HostState.FrameSeen(3), s)
        f.event(HostState.Interactive(3, "com.example.music/.Main"), s)
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, "com.android.permissioncontroller/.X", AppLeftReason.DENIED_SURFACE)))
        runCurrent()

        f.send(SurfaceIntent.AppPaneButton(clock, AppPaneAction.OPEN_ON_PHONE))
        runCurrent()
        // It went to the phone's own screen, which is no reason to fetch it back from the question.
        f.send(AppPaneIntent.Event(PaneEvent.AppLeft(s.number, s.generation, null, AppLeftReason.CLOSED)))
        runCurrent()
        assertEquals("not started again", s.generation, f.slot().generation)
        assertEquals("says why, with Try again", PaneFailure.ASKS_FIRST, f.slot().failure)
        val cover = WindowCovers.of(
            AppPanePresenter.render(clock, music.packageName, "Music", f.state.appContext(onPhone = true), boundHere = true),
            WindowSituation(ModeState.On("test", emptySet())),
        )!!
        assertEquals(
            "it can be closed as well", listOf(CoverAction.OPEN_ON_PHONE, CoverAction.TRY_AGAIN, CoverAction.CLOSE),
            listOf(cover.action, cover.secondAction, cover.thirdAction),
        )

        // Back in Autobahn it is tried again without a press, and only once.
        f.send(AppPaneIntent.CameBack)
        runCurrent()
        val again = f.slot().generation
        assertTrue(again > s.generation)
        f.event(HostState.Failed("it still asks"), f.slot())
        f.send(AppPaneIntent.CameBack)
        runCurrent()
        assertEquals(again, f.slot().generation)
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
            clock, music.packageName, "Music", (if (onPhone) f.state else f.onCar).appContext(onPhone), boundHere = bound,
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
    fun aRetryNoticeFromWindowsGoesWhenThatFailsTooAndTheWindowHasTheTypedReason() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(clock, music))
        runCurrent()
        val slot = f.slot()
        f.send(
            AppPaneIntent.Notice(
                dev.quantumbagel.autobahn.windows.pane.PaneNotice.Retrying(
                    slot.number, slot.generation, dev.quantumbagel.autobahn.windows.pane.PaneFailure.NOT_SETTLED, "slow",
                ),
            ),
        )
        runCurrent()
        assertNotEquals("it goes on, and only takes long to get its new size", NoticeKind.PANE_RETRYING, f.state.notice?.kind)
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
        assertEquals("it is read out, so the app has its name", "Music didn't get a display within 5 s", f.slot().reason)
        assertNull("nobody says any more that it is being opened", f.state.notice)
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
            clock, music.packageName, "Music", AppPaneContext(mapOf(clock to fakeSlot()), modeOn = true, liveHere = true),
        )
        val on = dev.quantumbagel.autobahn.windows.ModeState.On("1", emptySet())
        fun says(r: AppPaneRender, goesOn: Boolean) = WindowCovers.of(
            r, WindowSituation(on, lock = if (goesOn) PhoneLock.OPEN else PhoneLock.LOCKED, onPhone = false, phone = PhoneLock.LOCKED),
        )
        assertEquals(R.string.window_phone_locked, says(render, goesOn = false)!!.message)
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
            dev.quantumbagel.autobahn.home.InstalledApps { it == "com.example.music" },
            dev.quantumbagel.autobahn.home.FakeMessages,
        ) { on }.check(content) == dev.quantumbagel.autobahn.core.edit.CapabilityVerdict.Supported
}
