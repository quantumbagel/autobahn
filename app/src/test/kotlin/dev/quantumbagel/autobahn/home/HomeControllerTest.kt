// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.headless.TapResult
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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

class HomeControllerTest {
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")

    private fun TestScope.started(fixture: HomeFixture = HomeFixture(this)): HomeFixture {
        fixture.controller.start()
        runCurrent()
        return fixture
    }

    @Test
    fun savedLayoutIsPublishedBeforeAnyOptionalServiceStarts() = runTest {
        val log = mutableListOf<String>()
        lateinit var fixture: HomeFixture
        val recorder = OptionalService { _ ->
            val s = fixture.state
            log += "optional started; ready=${s.ready}; layout=${s.document != null}"
        }
        // An optional service that never finishes must not hold up Home or its intents.
        val stuck = OptionalService { scope -> scope.launch { awaitCancellation() } }
        fixture = HomeFixture(
            this,
            openStore = {
                log += "store opened"
                OpenedStore(InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L }), null)
            },
            optional = listOf(stuck, recorder),
        )
        assertFalse(fixture.state.ready)
        fixture.controller.start()
        runCurrent()

        assertEquals(listOf("store opened", "optional started; ready=true; layout=true"), log)
        fixture.send(EditIntent.ChooseContent(p2, PaneContent.Empty))
        runCurrent()
        assertEquals(PaneContent.Empty, fixture.state.document!!.layout.content(p2))
    }

    @Test
    fun aTapOnTheCounterAndAHeadlessTapHitTheSameState() = runTest {
        val f = started()
        f.send(SurfaceIntent.PaneTapped(p2, 10.0, 10.0))
        runCurrent()
        assertEquals(1L, f.counters.count(p2))

        val headless = f.controller.headlessFor(f.profile)
        val px = headless.layout().pane(p2)!!.boundsPx
        val result = headless.tap((px.left + px.right) / 2, (px.top + px.bottom) / 2)
        assertEquals(TapResult.Tile(p2, "counter", TapEffect.Changed("count 2")), result)
        assertEquals(2L, f.counters.count(p2))
    }

    @Test
    fun tappingAnEmptyPaneOpensThePickerAndAChoiceIsCommittedThroughTheEditor() = runTest {
        val f = started()
        f.send(EditIntent.ChooseContent(p2, PaneContent.Empty))
        runCurrent()
        f.send(SurfaceIntent.PaneTapped(p2, 20.0, 20.0))
        runCurrent()
        assertEquals(Sheet.ContentPicker(p2), f.state.sheet)

        val before = f.state.document!!.revision
        f.send(EditIntent.ChooseContent(p2, PaneContent.Tile("clock")))
        runCurrent()
        val after = f.state.document!!
        assertNull(f.state.sheet)
        assertTrue(after.revision > before)
        assertEquals(PaneContent.Tile("clock", mapOf("format" to "system")), after.layout.content(p2))
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
        assertTrue(f.state.notice!!.offerUndo)

        f.send(EditIntent.Undo)
        runCurrent()
        assertEquals(PaneContent.Empty, f.state.document!!.layout.content(p2))
        assertEquals(NoticeKind.UNDONE, f.state.notice!!.kind)
    }

    @Test
    fun longPressOpensThePickerWhenOffTrip() = runTest {
        val f = started()
        f.send(SurfaceIntent.PaneLongPressed(p1))
        runCurrent()
        assertEquals(Sheet.ContentPicker(p1), f.state.sheet)
    }

    @Test
    fun swapCloseFullscreenAndHomeAllGoThroughTheEditor() = runTest {
        val f = started()
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        assertTrue(f.state.editing)

        f.send(SurfaceIntent.PaneControl(p1, PaneAction.SWAP))
        runCurrent()
        assertEquals(p1, f.state.swapSource)
        f.send(SurfaceIntent.PaneTapped(p3, 5.0, 5.0))
        runCurrent()
        assertNull(f.state.swapSource)
        assertEquals(listOf(p3, p2, p1), f.state.document!!.layout.wide.leaves())

        f.send(SurfaceIntent.PaneControl(p2, PaneAction.CLOSE))
        runCurrent()
        assertEquals(listOf(p1, p3), f.state.document!!.layout.ids)
        assertEquals(listOf(p3, p1), f.state.document!!.layout.wide.leaves())

        f.send(SurfaceIntent.PaneControl(p1, PaneAction.FULLSCREEN))
        runCurrent()
        assertEquals(p1, f.state.document!!.fullscreen)

        f.send(SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertNull(f.state.document!!.fullscreen)
        assertFalse(f.state.editing)
        assertNull(f.state.sheet)

        // With nothing left to exit, Home opens the Home menu.
        f.send(SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheet)
    }

    @Test
    fun aDividerDragIsATemporaryPreviewCommittedOnRelease() = runTest {
        val store = InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L })
        val f = started(HomeFixture(this, openStore = { OpenedStore(store, null) }))
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        val commits = store.commits
        val root = DividerRef(emptyList(), 0)

        f.send(SurfaceIntent.DividerDragged(root, 40.0), SurfaceIntent.DividerDragged(root, 40.0))
        runCurrent()
        assertTrue(f.state.unsaved)
        assertEquals(commits, store.commits)
        val weights = (f.state.document!!.layout.wide as LayoutNode.Split).children.map { it.weight }
        assertTrue("left side grew: $weights", weights[0] > weights[1])

        f.send(SurfaceIntent.DividerReleased)
        runCurrent()
        assertFalse(f.state.unsaved)
        assertEquals(commits + 1, store.commits)
        assertEquals(weights, (store.read().head.document.layout.wide as LayoutNode.Split).children.map { it.weight })
    }

    @Test
    fun aFitRejectionShowsTheStagesReasonAndChangesNothing() = runTest {
        // Only the display a layout is for refuses.
        val f = started()
        f.connectCar(dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.COMPACT)
        val theme = f.state.document!!.theme
        f.send(EditIntent.SetTheme(theme.copy(textScale = 1.5)))
        runCurrent()
        val before = f.onCar.document!!

        // At this text size Places is 300 dp high, which leaves too little under it however far the others shrink.
        f.sendOnCar(EditIntent.ChooseContent(p2, PaneContent.Tile("places")))
        runCurrent()
        val notice = f.onCar.notice!!
        assertEquals(NoticeKind.REJECTED_FIT, notice.kind)
        assertEquals("Compact car", notice.subject)
        val detail = notice.detail!!
        assertEquals("Navigation needs more room on Compact car.", detail)
        assertEquals(before, f.onCar.document)

        // The same change of the phone's layout is made, with a word about the car displays.
        f.send(EditIntent.ChooseContent(p2, PaneContent.Tile("places")))
        runCurrent()
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
        assertEquals(setOf(ArrangeTarget.WIDE_CAR, ArrangeTarget.COMPACT_CAR), f.state.notice!!.tooSmallOn)
        assertTrue(f.state.notice!!.offerUndo)

        // Said once: the next change did not make it too small.
        f.send(EditIntent.Pin("com.example.music", "Music"))
        runCurrent()
        assertEquals(emptySet<ArrangeTarget>(), f.state.notice!!.tooSmallOn)
    }

    @Test
    fun capabilityRefusalExplainsWhatAnAppPaneNeeds() = runTest {
        val f = started()
        f.send(EditIntent.ChooseContent(p1, PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")))
        runCurrent()
        assertEquals(NoticeKind.REJECTED_CAPABILITY, f.state.notice!!.kind)
        assertEquals("Music needs App windows", f.state.notice!!.detail)
        f.send(EditIntent.ChooseContent(p1, PaneContent.App("com.example.music", HostingMode.SYSTEM_SPLIT, "Music")))
        runCurrent()
        assertEquals("Music in a pane arrives later", f.state.notice!!.detail)
    }

    @Test
    fun saveAsSwitchAndResetUseNamedScreens() = runTest {
        val f = started()
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        assertEquals(listOf("Weekend"), f.state.namedScreens)
        assertEquals(NoticeKind.SAVED_AS, f.state.notice!!.kind)
        val weekend = f.state.document!!.layout

        f.send(EditIntent.ChooseContent(p1, PaneContent.Empty))
        runCurrent()
        assertNotEquals(weekend, f.state.document!!.layout)

        f.send(EditIntent.SwitchTo("weekend"))
        runCurrent()
        assertEquals(weekend, f.state.document!!.layout)
        assertEquals("Weekend", f.state.document!!.activeScreen)

        f.send(EditIntent.ChooseContent(p1, PaneContent.Empty), EditIntent.Reset)
        runCurrent()
        assertEquals(DefaultScreens.builtIn().layout, f.state.document!!.layout)
        assertEquals(NoticeKind.RESET, f.state.notice!!.kind)
    }

    @Test
    fun pinLaunchAndUnpinARailShortcut() = runTest {
        val f = started()
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.send(ShellIntent.OpenSheet(Sheet.PinPicker))
        runCurrent()
        assertEquals(listOf(LaunchableApp("com.example.music", "Music")), f.state.pinCandidates)

        f.send(EditIntent.Pin("com.example.music", "Music"))
        runCurrent()
        assertEquals(listOf(Shortcut("com.example.music", "Music")), f.state.document!!.rail.shortcuts)
        val item = RailItem.App(Shortcut("com.example.music", "Music"))

        f.send(SurfaceIntent.RailTapped(item))
        runCurrent()
        assertEquals(listOf(HomeEffect.LaunchApp("com.example.music", "Music")), effects)

        // A car session with nothing proving Park: the shortcut opens the app just the same.
        f.localMonitor.onLink(dev.quantumbagel.autobahn.vehicle.policy.LinkEvent.LinkUp("trip"))
        runCurrent()
        assertTrue(f.state.drive.restricted)
        f.send(SurfaceIntent.RailTapped(item))
        runCurrent()
        assertEquals(List(2) { HomeEffect.LaunchApp("com.example.music", "Music") }, effects)
        assertNotEquals(NoticeKind.LAUNCH_BLOCKED, f.state.notice?.kind)
        f.localMonitor.onLink(dev.quantumbagel.autobahn.vehicle.policy.LinkEvent.SurfaceReleased("trip"))
        runCurrent()

        f.send(ShellIntent.EnterEdit, SurfaceIntent.RailTapped(item))
        runCurrent()
        assertTrue(f.state.document!!.rail.shortcuts.isEmpty())

        f.send(EditIntent.Pin("org.example.absent", "Absent"))
        runCurrent()
        assertEquals(NoticeKind.REJECTED_CAPABILITY, f.state.notice!!.kind)
        assertEquals("Absent is not installed", f.state.notice!!.detail)
    }

    @Test
    fun intentsFromAnotherDisplayAreHitTestedAndPlannedOnThatDisplay() = runTest {
        val phone = dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.PORTRAIT_PHONE
        val car = dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.WIDE_CAR
        val f = started(HomeFixture(this, profile = phone))
        f.connectCar(car)
        val before = f.state.document!!.layout

        // A tap in the car picture's dp runs the counter's own handler, as a phone tap does.
        f.send(OnDisplay(car, SurfaceIntent.PaneTapped(p2, 10.0, 10.0)))
        runCurrent()
        assertEquals(1L, f.counters.count(p2))

        // A swap from the car changes the (wide) arrangement of the car's own layout only.
        f.send(OnDisplay(car, EditIntent.SwapPanes(p1, p3)))
        runCurrent()
        val afterCar = f.onCar.document!!.layout
        assertEquals(before, f.state.document!!.layout)
        assertEquals(listOf(p3, p2, p1), afterCar.wide.leaves())
        assertEquals(before.portrait, afterCar.portrait)

        // The phone's own (portrait) profile is back for the next intent: this swap changes the portrait arrangement.
        f.send(EditIntent.SwapPanes(p1, p2))
        runCurrent()
        assertEquals(before.wide, f.state.document!!.layout.wide)
        assertEquals(afterCar, f.onCar.document!!.layout)
        assertNotEquals(before.portrait, f.state.document!!.layout.portrait)
        assertEquals(phone, f.state.profile)

        // A wrapped display change is refused, so it cannot leak past the wrapper.
        f.send(OnDisplay(car, ShellIntent.ProfileChanged(car)))
        runCurrent()
        assertEquals(phone, f.state.profile)
    }

    @Test
    fun backStepsOutOneLevelAtATime() = runTest {
        val f = started()
        f.send(SurfaceIntent.PaneControl(p1, PaneAction.FULLSCREEN), ShellIntent.EnterEdit)
        runCurrent()
        f.send(SurfaceIntent.PaneControl(p1, PaneAction.SWAP), ShellIntent.OpenSheet(Sheet.HomeMenu))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheet)

        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)
        assertEquals(p1, f.state.swapSource)

        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.swapSource)
        assertTrue(f.state.editing)

        f.send(ShellIntent.Back)
        runCurrent()
        assertFalse(f.state.editing)
        assertEquals(p1, f.state.document!!.fullscreen)

        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.document!!.fullscreen)

        // Nothing left: Back changes nothing.
        val doc = f.state.document
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals(doc, f.state.document)
        assertNull(f.state.sheet)
    }

    @Test
    fun talkOpensTheAssistantOffSheetAndHomeClosesIt() = runTest {
        val f = started()
        f.send(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertEquals(Sheet.AssistantOff, f.state.sheet)
        f.send(SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertNull(f.state.sheet)
    }

    @Test
    fun onAPortraitPhoneTheRailIsAtTheBottomAndADragMovesThePortraitArrangementByExactlyTheDrag() = runTest {
        val portrait = dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.PORTRAIT_PHONE
        val store = InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L })
        val f = started(HomeFixture(this, openStore = { OpenedStore(store, null) }, profile = portrait))
        val layout = f.controller.headlessFor(portrait).layout()
        assertEquals(dev.quantumbagel.autobahn.core.screen.DockPosition.BOTTOM, layout.rail.dock)
        assertEquals(LayoutSolver.RAIL_BAR_DP, layout.rail.boundsDp.height, 0.001)
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        // The portrait arrangement is one column [p1, p2, p3]; its first divider is at the root, index 0.
        val ref = DividerRef(emptyList(), 0)
        val before = f.controller.headlessFor(portrait).layout().pane(p1)!!.boundsDp.height
        f.send(SurfaceIntent.DividerDragged(ref, 30.0), SurfaceIntent.DividerReleased)
        runCurrent()
        val after = f.controller.headlessFor(portrait).layout().pane(p1)!!.boundsDp.height
        assertEquals(30.0, after - before, 0.01)
        val saved = store.read().head.document.layout
        assertEquals(DefaultScreens.builtIn().layout.wide, saved.wide)
        assertEquals(DefaultScreens.builtIn().layout.compact, saved.compact)
        assertNotEquals(DefaultScreens.builtIn().layout.portrait, saved.portrait)
    }

    @Test
    fun renameAndDeleteSavedScreensDeleteNeedsConfirmation() = runTest {
        val f = started()
        f.send(EditIntent.SaveAs("Weekend"))
        runCurrent()
        f.send(EditIntent.RenameScreen("weekend", "Trip"))
        runCurrent()
        assertEquals(listOf("Trip"), f.state.namedScreens)
        assertEquals("Trip", f.state.document!!.activeScreen)
        assertEquals(NoticeKind.RENAMED, f.state.notice!!.kind)

        // Without the person's yes, :core refuses and says why; nothing is deleted.
        f.send(EditIntent.DeleteScreen("Trip", confirmed = false))
        runCurrent()
        assertEquals(NoticeKind.REJECTED_REQUEST, f.state.notice!!.kind)
        assertEquals(listOf("Trip"), f.state.namedScreens)

        val layout = f.state.document!!.layout
        f.send(EditIntent.DeleteScreen("Trip", confirmed = true))
        runCurrent()
        assertTrue(f.state.namedScreens.isEmpty())
        assertEquals(NoticeKind.DELETED, f.state.notice!!.kind)
        assertEquals("the live layout stays", layout, f.state.document!!.layout)
        assertNull(f.state.document!!.activeScreen)
    }

    @Test
    fun theAutomaticRailFollowsTheShapeAndAnExplicitChoiceHoldsEverywhere() = runTest {
        val f = started()
        val doc = f.state.document!!
        assertTrue(doc.rail.autoDock)
        f.send(EditIntent.SetDock(dev.quantumbagel.autobahn.core.screen.DockPosition.END))
        runCurrent()
        assertFalse(f.state.document!!.rail.autoDock)
        val phone = dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.PORTRAIT_PHONE
        assertEquals(
            dev.quantumbagel.autobahn.core.screen.DockPosition.END,
            f.controller.headlessFor(phone).layout().rail.dock
        )
        f.send(EditIntent.UseDefaultDock)
        runCurrent()
        assertTrue(f.state.document!!.rail.autoDock)
        assertEquals(
            dev.quantumbagel.autobahn.core.screen.DockPosition.BOTTOM,
            f.controller.headlessFor(phone).layout().rail.dock
        )
    }

    @Test
    fun aTilesChoiceIsOpenedFromItsWindowOnTheDisplayTouchedAndSavedLikeAnyChange() = runTest {
        val f = started()
        val car = dev.quantumbagel.autobahn.core.geometry.DisplayProfiles.WIDE_CAR
        f.connectCar(car)
        val before = f.state.document!!
        val pane = before.layout.panes.first { (it.content as? PaneContent.Tile)?.tileId == "vehicle" }.id
        f.send(OnDisplay(car, SurfaceIntent.PaneControl(pane, PaneAction.SETTINGS)))
        runCurrent()
        assertEquals(Sheet.TileSettings(pane), f.onCar.sheetFor(onCar = true))
        assertNull(f.state.sheetFor(onCar = false))
        val gear = PaneContent.Tile("vehicle", mapOf("reading" to "gear"))
        f.send(OnDisplay(car, EditIntent.ChooseContent(pane, gear)))
        runCurrent()
        assertNull(f.onCar.sheet)
        assertEquals(gear, f.onCar.document!!.layout.content(pane))
        assertEquals(before, f.state.document)
        f.sendOnCar(EditIntent.Undo)
        runCurrent()
        assertEquals(before.layout, f.onCar.document!!.layout)
    }
}
