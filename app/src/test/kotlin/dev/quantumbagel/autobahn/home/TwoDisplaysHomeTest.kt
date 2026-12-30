// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.tile.TestTiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.allSets
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.store.CarScreenStores
import dev.quantumbagel.autobahn.core.store.CommitResult
import dev.quantumbagel.autobahn.core.store.InMemoryCarScreenStores
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.store.ScreenStore
import dev.quantumbagel.autobahn.core.store.StoreTransaction
import dev.quantumbagel.autobahn.panes.AppPanePresenter
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** The phone and the connected car have a current layout each. */
@OptIn(ExperimentalCoroutinesApi::class)
class TwoDisplaysHomeTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val music = PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")
    private val maps = PaneContent.App("com.example.maps", HostingMode.EMBEDDED, "Maps")

    private fun TestScope.home(openStore: (() -> OpenedStore)? = null): HomeFixture {
        val store = { OpenedStore(InMemoryScreenStore(TestTiles.screen(), Clock { 1_000L }), null) }
        val f = HomeFixture(
            this, openStore ?: store, installed = setOf(music.packageName, maps.packageName), appWindowsOn = true,
        )
        f.controller.start()
        f.send(AppPaneIntent.Mode(on = true))
        runCurrent()
        return f
    }

    private fun HomeFixture.shown(slot: dev.quantumbagel.autobahn.panes.AppPaneSlot) {
        val app = "${slot.content.packageName}/.Main"
        for (state in listOf(HostState.FrameSeen(3), HostState.AppConfirmed(3, app), HostState.Interactive(3, app))) {
            send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, state)))
        }
    }

    private fun HomeUiState.show(pane: PaneId, onPhone: Boolean): AppPaneShow =
        AppPanePresenter.render(pane, "x", "X", appContext(onPhone), interactive = true).show

    @Test
    fun connectingAndDisconnectingLeavesThePhoneAsItWas() = runTest {
        val f = home()
        f.send(EditIntent.SaveAs("Work"), EditIntent.Pin(maps.packageName, "Maps"))
        runCurrent()
        val phone = f.state

        f.connectCar()
        runCurrent()
        assertEquals("a new car starts with the phone's layout and pins", phone.document!!.layout, f.onCar.document!!.layout)
        assertEquals(phone.document.rail, f.onCar.document!!.rail)
        f.sendOnCar(
            EditIntent.ChooseContent(p1, PaneContent.Tile("vehicle")), EditIntent.Pin(music.packageName, "Music"),
            EditIntent.SaveAs("Drive"),
        )
        runCurrent()
        val car = f.onCar.document!!
        assertEquals(2, car.rail.shortcuts.size)
        f.disconnectCar()
        runCurrent()
        assertEquals(phone.document, f.state.document)
        assertEquals("saved layouts are for both", listOf("Work", "Drive"), f.state.namedScreens)
        assertNull(f.onCar.document)

        // Its Undo is its own too: the phone's goes back before the pin, not to anything the car did.
        f.send(EditIntent.Undo)
        runCurrent()
        assertTrue(f.state.document!!.rail.shortcuts.isEmpty())

        f.connectCar()
        runCurrent()
        assertEquals(car.layout, f.onCar.document!!.layout)
        assertEquals(car.rail, f.onCar.document!!.rail)
        assertTrue(f.onCar.undoAvailable)

        // Another car is another display.
        f.disconnectCar()
        f.connectCar(DisplayProfiles.COMPACT, key = "picture:800x480@160")
        runCurrent()
        assertEquals(f.state.document!!.layout, f.onCar.document!!.layout)
    }

    @Test
    fun aCarOnWhichThePhonesLayoutIsTooTightStartsWithOneThatFits() = runTest {
        val f = home()
        f.send(EditIntent.AddWindow, ShellIntent.CloseSheet)
        f.state.document!!.layout.panes.forEach { f.send(EditIntent.ChooseContent(it.id, PaneContent.Tile("places"))) }
        runCurrent()
        val phone = f.state.document!!
        val small = DisplayProfile("Car display", 800, 400, 160)
        assertTrue(f.controller.editor!!.liveProblems(listOf(small)).isNotEmpty())
        f.connectCar(small)
        runCurrent()
        assertEquals(TestTiles.screen().layout, f.onCar.document!!.layout)
        assertEquals(phone, f.state.document)
    }

    @Test
    fun aCarStartsWithTheSetsThatHaveRoomThere() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(p1, PaneContent.Tile("places")), EditIntent.ChooseContent(p2, PaneContent.Tile("places")))
        f.send(EditIntent.NewSet(music))
        runCurrent()
        f.send(EditIntent.VisitSet(f.state.document!!.lastSet!!.id))
        runCurrent()
        val phone = f.state.document!!
        assertEquals(2, phone.allSets.size)
        val small = DisplayProfile("Car display", 800, 400, 160)
        assertTrue("what is on screen is too much for it", f.controller.editor!!.liveProblems(listOf(small)).isNotEmpty())
        f.connectCar(small)
        runCurrent()
        val car = f.onCar.document!!
        assertEquals("so it starts with the set that isn't, and only that", listOf(music), car.allSets.flatMap { set -> set.layout.panes.map { it.content } })
        assertEquals(phone, f.state.document)
    }

    @Test
    fun aTabletsManyWindowsAndPinsStayOnTheTablet() = runTest {
        val f = home()
        while (f.state.document!!.layout.panes.size < 7) {
            f.send(EditIntent.AddWindow, ShellIntent.CloseSheet)
            runCurrent()
        }
        f.send(EditIntent.MinimizePane(p1), EditIntent.MinimizePane(p2))
        f.send(EditIntent.SaveAs("Desk"))
        runCurrent()
        assertEquals(listOf(p2, p1), f.state.document!!.layout.minimizedPanes)
        val desk = f.state.document!!
        f.connectCar()
        f.sendOnCar(EditIntent.SwitchTo("Desk"))
        runCurrent()
        assertEquals("a usual car display starts with one it has room for", 3, f.onCar.document!!.layout.panes.size)
        assertEquals(NoticeKind.REJECTED_FIT, f.onCar.notice!!.kind)
        assertEquals("A layout holds at most 4 windows on Wide car.", f.onCar.notice!!.detail)
        assertEquals(desk, f.state.document)

        val large = DisplayProfile("Large car", 1920, 1080, 160)
        f.disconnectCar()
        f.connectCar(large, key = "large")
        runCurrent()
        assertEquals("one with the room takes it all", desk.layout, f.onCar.document!!.layout)
    }

    @Test
    fun anAppInBothLayoutsRunsOnceAndThePhoneSaysWhereItIs() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(p1, music))
        runCurrent()
        f.shown(f.state.appPanes.getValue(p1))
        runCurrent()
        val slot = f.state.appPanes.getValue(p1)
        f.connectCar()
        f.sendOnCar(EditIntent.SwapPanes(p1, p2))
        runCurrent()
        assertEquals("one app", mapOf(slot.number to slot.generation), f.controller.apps.value)
        assertEquals(AppPaneShow.LIVE, f.onCar.show(p1, onPhone = false))
        assertEquals(AppPaneShow.ELSEWHERE, f.state.show(p1, onPhone = true))

        // The car's window gets another app: music goes on on the phone, maps starts on the car, each in its own "p1".
        f.sendOnCar(EditIntent.ChooseContent(p1, maps))
        runCurrent()
        assertEquals(AppPaneShow.LIVE, f.state.show(p1, onPhone = true))
        assertEquals("not started again", slot.number to slot.generation, f.state.appPanes.getValue(p1).let { it.number to it.generation })
        val onCar = f.onCar.appPanes.getValue(p1)
        assertEquals(maps, onCar.content)
        assertNotEquals(slot.number, onCar.number)
        assertEquals(2, f.controller.apps.value.size)

        // And back: what the phone runs is what the car takes over.
        f.sendOnCar(EditIntent.ChooseContent(p1, music))
        runCurrent()
        assertEquals(slot.number, f.onCar.appPanes.getValue(p1).number)
        assertEquals(AppPaneShow.ELSEWHERE, f.state.show(p1, onPhone = true))
        f.disconnectCar()
        runCurrent()
        assertEquals(AppPaneShow.LIVE, f.state.show(p1, onPhone = true))
        assertEquals(mapOf(slot.number to slot.generation), f.controller.apps.value)
    }

    @Test
    fun anAppThatGoesOnWhenTheOtherDisplaysWindowClosesKeepsItsFocusAndBack() = runTest {
        val f = home()
        f.send(EditIntent.ChooseContent(p1, music))
        f.connectCar()
        runCurrent()
        f.shown(f.onCar.appPanes.getValue(p1))
        f.sendOnCar(SurfaceIntent.AppPaneTouched(p1))
        runCurrent()
        assertEquals(p1, f.onCar.focusedApp)
        assertNull("it is not the phone's to go back in", f.state.focusedApp)
        val number = f.onCar.appPanes.getValue(p1).number

        f.send(EditIntent.ChooseContent(p1, PaneContent.Empty), ShellIntent.Back)
        runCurrent()
        assertEquals(emptyList<String>(), f.appCalls)
        assertEquals(p1, f.onCar.focusedApp)
        assertEquals(number, f.onCar.appPanes.getValue(p1).number)
        f.sendOnCar(ShellIntent.Back)
        runCurrent()
        assertEquals(listOf("back $number"), f.appCalls)
        f.send(SurfaceIntent.PaneTapped(p2, 5.0, 5.0))
        runCurrent()
        assertEquals("a tap on the phone leaves the car's app its focus", p1, f.onCar.focusedApp)
    }

    @Test
    fun anAppThatDoesNotAppearOnTheCarIsSaidAndRetriedThere() = runTest {
        val f = home()
        f.connectCar()
        f.sendOnCar(EditIntent.ChooseContent(p1, music))
        runCurrent()
        val slot = f.onCar.appPanes.getValue(p1)
        f.send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, HostState.Failed("gone"))))
        runCurrent()
        val notice = f.onCar.notice!!
        assertEquals(NoticeKind.PANE_FAILED, notice.kind)
        assertEquals("Music", notice.subject)
        assertNull(f.state.notice)
        f.sendOnCar(AppPaneIntent.Retry(notice.recovery!!.requestId, p1))
        runCurrent()
        assertTrue(f.controller.carEditor!!.outcome(notice.recovery.requestId) is EditOutcome.Pending)
        f.shown(f.onCar.appPanes.getValue(p1))
        runCurrent()
        assertTrue(f.controller.carEditor!!.outcome(notice.recovery.requestId) is EditOutcome.AllAppeared)
    }

    @Test
    fun theCompanionPageChangesTheCarsLayoutAndItsUndoIsAboutThatOne() = runTest {
        val f = home()
        f.send(EditIntent.SaveAs("Work"), EditIntent.ChooseContent(p1, PaneContent.Empty), EditIntent.SaveAs("Bare"))
        f.send(ForCar(EditIntent.SwitchTo("Work")))
        runCurrent()
        assertEquals(HomeController.CAR_GONE, f.state.notice!!.detail)

        f.connectCar()
        f.send(ForCar(EditIntent.SwitchTo("Work")))
        runCurrent()
        assertEquals("Work", f.onCar.document!!.activeScreen)
        assertEquals("Bare", f.state.document!!.activeScreen)
        val notice = f.state.notice!!
        assertEquals("said where it was asked", NoticeKind.SWITCHED, notice.kind)
        assertNull(f.onCar.notice)
        f.send(notice.undo)
        runCurrent()
        assertEquals("Bare", f.onCar.document!!.activeScreen)
        assertEquals("Bare", f.state.document!!.activeScreen)
    }

    @Test
    fun theThemeIsForBothAndACarsDayOrNightDoesNotReachThePhone() = runTest {
        val f = home()
        val theme = f.state.document!!.theme
        f.send(EditIntent.SetTheme(theme.copy(mode = ThemeMode.DAY)))
        f.car = DisplayProfiles.WIDE_CAR
        f.send(CarScreenIntent.Connected("a", DisplayProfiles.WIDE_CAR, mode = ThemeMode.NIGHT))
        runCurrent()
        assertEquals(ThemeMode.DAY, f.state.document!!.theme.mode)
        assertEquals(ThemeMode.NIGHT, f.onCar.document!!.theme.mode)
        f.send(EditIntent.SetTheme(theme.copy(mode = ThemeMode.HIGH_CONTRAST)))
        runCurrent()
        assertEquals(ThemeMode.HIGH_CONTRAST, f.onCar.document!!.theme.mode)
    }

    @Test
    fun aCarWhoseLayoutCannotBeKeptStillGetsOneAndSaysSo() = runTest {
        val broken = object : CarScreenStores {
            override fun cars() = emptySet<String>()
            override fun open(car: String, first: () -> ScreenDocument): ScreenStore = throw IOException("disk full")
            override fun forget(car: String) = Unit
        }
        val f = home { OpenedStore(InMemoryScreenStore(TestTiles.screen(), Clock { 0L }), null, broken) }
        f.connectCar()
        runCurrent()
        assertEquals(NoticeKind.STORE_UNAVAILABLE, f.onCar.notice!!.kind)
        f.sendOnCar(EditIntent.ChooseContent(p1, PaneContent.Empty))
        runCurrent()
        assertEquals(PaneContent.Empty, f.onCar.document!!.layout.content(p1))
        assertFalse(f.state.document!!.layout.content(p1) == PaneContent.Empty)
    }

    @Test
    fun aCarWhoseLayoutFailsInAnotherWayStillGetsOneAndLeavesTheNextCarAlone() = runTest {
        val real = InMemoryCarScreenStores(Clock { 0L })
        var failing = true
        val stores = object : CarScreenStores by real {
            override fun open(car: String, first: () -> ScreenDocument): ScreenStore {
                val store = real.open(car, first)
                if (car == "odd") error("a damaged index")
                return object : ScreenStore by store {
                    override fun commit(transaction: StoreTransaction): CommitResult =
                        if (failing) error("the disk is gone") else store.commit(transaction)
                }
            }
        }
        val f = home { OpenedStore(InMemoryScreenStore(TestTiles.screen(), Clock { 0L }), null, stores) }
        f.connectCar(key = "odd")
        runCurrent()
        assertEquals(TestTiles.screen().layout, f.onCar.document!!.layout)
        assertEquals(NoticeKind.STORE_UNAVAILABLE, f.onCar.notice!!.kind)
        f.disconnectCar()

        // One that fails as it is put away is gone all the same.
        f.connectCar(key = "a")
        f.sendOnCar(EditIntent.Resize(DividerRef(emptyList(), 0), 40.0))
        runCurrent()
        assertTrue(f.controller.carEditor!!.hasUnsavedChanges)
        f.disconnectCar()
        runCurrent()
        assertNull(f.controller.carEditor)
        assertNull(f.onCar.document)

        failing = false
        f.connectCar(key = "b")
        f.sendOnCar(EditIntent.ChooseContent(p1, PaneContent.Empty))
        runCurrent()
        assertEquals(PaneContent.Empty, f.onCar.document!!.layout.content(p1))
    }

    /** What a card or a route opens is to be used. A tap puts an app beside the others, however little is left. */
    @Test
    fun anAppThatIsOpenedToShowSomethingGetsTheRoomForItOnThatDisplayOnly() = runTest {
        val apps = listOf("a", "b", "c").map { "com.example.$it" }
        val f = HomeFixture(this, installed = apps.toSet(), appWindowsOn = true)
        f.controller.start()
        f.connectCar()
        f.send(AppPaneIntent.Mode(true))
        runCurrent()
        val phone = f.state.document!!
        fun shown() = f.onCar.document!!.layout.panes.mapNotNull { (it.content as? PaneContent.App)?.label }
        apps.take(2).forEach { f.sendOnCar(ShellIntent.OpenApp(it, it.last().toString())) }
        runCurrent()
        assertEquals(listOf("a", "b"), shown().sorted())
        f.sendOnCar(ShellIntent.OpenApp(apps[2], "c", asked = true))
        runCurrent()
        assertEquals(listOf("c"), shown())
        assertEquals("the others stay in theirs", 2, f.onCar.document!!.allSets.size)
        f.sendOnCar(EditIntent.Undo)
        runCurrent()
        assertEquals(listOf("a", "b"), shown().sorted())
        f.sendOnCar(ShellIntent.OpenApp(apps[2], "c"))
        runCurrent()
        assertEquals("by a tap", listOf("a", "b", "c"), shown().sorted())
        f.sendOnCar(ShellIntent.OpenApp(apps[2], "c", asked = true))
        runCurrent()
        val at = LayoutSolver().solve(f.onCar.document!!, f.car!!).panes.maxBy { it.boundsDp.width * it.boundsDp.height }
        assertEquals("asked for, the small one is the large one", "c", (at.content as PaneContent.App).label)
        assertEquals("the phone has no part in it", phone, f.state.document)
    }

    @Test
    fun aNoticeIsForBothDisplaysOrForTheOneItIsAbout() = runTest {
        val f = home()
        f.connectCar()
        runCurrent()
        f.controller.tell("Bring the charger")
        assertEquals(listOf("Bring the charger", "Bring the charger"), listOf(f.state, f.onCar).map { it.notice!!.detail })
        f.controller.tell("Only here", onCar = true)
        assertEquals(listOf("Bring the charger", "Only here"), listOf(f.state, f.onCar).map { it.notice!!.detail })
    }

    @Test
    fun aRemovedCarLosesItsLayoutUnlessItIsConnected() = runTest {
        val f = home()
        val key = "acme/roadster/2026"
        f.connectCar(key = key)
        f.sendOnCar(EditIntent.ChooseContent(p1, PaneContent.Tile("vehicle")))
        runCurrent()
        val own = f.onCar.document!!.layout
        f.send(CarScreenIntent.Forget(key))
        runCurrent()
        assertEquals("a connected car keeps what it shows", own, f.onCar.document!!.layout)
        f.disconnectCar()
        f.connectCar(key = key)
        runCurrent()
        assertEquals(own, f.onCar.document!!.layout)

        f.disconnectCar()
        f.send(CarScreenIntent.Forget(key), CarScreenIntent.Forget("never seen"))
        f.connectCar(key = key)
        runCurrent()
        assertEquals("a new car again", f.state.document!!.layout, f.onCar.document!!.layout)
    }

    @Test
    fun whatHappensOnOneDisplayIsSaidOnThatOneOnly() = runTest {
        val f = home()
        f.connectCar()
        f.sendOnCar(EditIntent.ChooseContent(p1, PaneContent.Empty), ShellIntent.OpenSheet(Sheet.HomeMenu))
        runCurrent()
        assertNull(f.state.notice)
        assertNull(f.state.sheet)
        assertEquals(NoticeKind.CHANGED, f.onCar.notice!!.kind)
        f.controller.explain("Nothing is playing.")
        assertEquals("a key pressed in the car", "Nothing is playing.", f.onCar.notice!!.detail)
        f.controller.reportProblem("X")
        assertEquals(NoticeKind.INTERNAL_PROBLEM, f.state.notice!!.kind)
        assertEquals(NoticeKind.INTERNAL_PROBLEM, f.onCar.notice!!.kind)
    }
}
