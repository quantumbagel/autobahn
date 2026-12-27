// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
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

/** "Arrange for": edits from the phone planned on a car preset's own arrangement, with fit shown for that display. */
class ArrangeForTest {
    private fun TestScope.editing(
        store: InMemoryScreenStore = InMemoryScreenStore(
            DefaultScreens.builtIn(),
            Clock { 0L })
    ): Pair<HomeFixture, InMemoryScreenStore> {
        val f = HomeFixture(this, openStore = { OpenedStore(store, null) })
        f.controller.start()
        runCurrent()
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        return f to store
    }

    private fun weights(node: LayoutNode?, path: List<Int> = emptyList()): List<Double> {
        var n = node as LayoutNode.Split
        path.forEach { n = n.children[it] as LayoutNode.Split }
        return n.children.map { it.weight }
    }

    @Test
    fun aDragWhileArrangingForTheCompactCarChangesOnlyItsArrangement() = runTest {
        val (f, store) = editing()
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        runCurrent()
        val a = f.state.arranging
        assertEquals(DisplayProfiles.COMPACT, a.profile)
        assertEquals(DisplayShape.COMPACT_LANDSCAPE, a.shape)
        assertTrue(a.own)
        val wideBefore = f.state.document!!.layout.wide
        val compactBefore = weights(f.state.document!!.layout.compact, listOf(0))

        // The compact default is Column[Row[p1, p2], p3]: the divider inside the row exists only there.
        val ref = DividerRef(listOf(0), 0)
        f.send(SurfaceIntent.DividerDragged(ref, 40.0), SurfaceIntent.DividerReleased)
        runCurrent()

        val saved = store.read().head.document.layout
        val compactAfter = weights(saved.compact, listOf(0))
        assertTrue("compact row changed: $compactBefore -> $compactAfter", compactAfter[0] > compactAfter[1])
        assertEquals(wideBefore, saved.wide)
    }

    @Test
    fun theCompactCarCanShareTheWideArrangementAndGetItsOwnAgainWithUndo() = runTest {
        val (f, _) = editing()
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR), ShellIntent.OwnArrangement(own = false))
        runCurrent()
        assertNull(f.state.document!!.layout.compact)
        assertFalse(f.state.arranging.own)
        assertEquals(DisplayShape.WIDE, f.state.arranging.sharesWith)

        f.send(ShellIntent.OwnArrangement(own = true))
        runCurrent()
        val layout = f.state.document!!.layout
        assertEquals(layout.wide, layout.compact)
        assertTrue(f.state.arranging.own)

        f.send(EditIntent.Undo)
        runCurrent()
        assertNull(f.state.document!!.layout.compact)
    }

    @Test
    fun theWideArrangementIsAlwaysItsOwn() = runTest {
        val (f, _) = editing()
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.WIDE_CAR))
        runCurrent()
        val before = f.state.document
        f.send(ShellIntent.OwnArrangement(own = false))
        runCurrent()
        assertEquals(before, f.state.document)
        assertEquals(DisplayShape.WIDE, f.state.arranging.shape)
        assertTrue(f.state.arranging.own)
    }

    @Test
    fun leavingEditModeArrangesForThisPhoneAgainAndArrangeForNeedsEditMode() = runTest {
        val (f, _) = editing()
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.WIDE_CAR))
        runCurrent()
        assertEquals(ArrangeTarget.WIDE_CAR, f.state.arranging.target)
        f.send(ShellIntent.ExitEdit, ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        runCurrent()
        assertEquals(Arranging(), f.state.arranging)
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        assertEquals(ArrangeTarget.THIS_PHONE, f.state.arranging.target)
        assertNull(f.state.arranging.profile)
    }

    @Test
    fun fitProblemsAreThoseOfTheDisplayBeingArranged() = runTest {
        // Three 280 dp Places tiles in one row: room on the wide car, not on the 800 dp compact one.
        val panes = (1..3).map { Pane(PaneId("p$it"), PaneContent.Tile("places")) }
        val doc = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        val (f, _) = editing(InMemoryScreenStore(doc, Clock { 0L }))
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.WIDE_CAR))
        runCurrent()
        assertEquals(emptyList<String>(), f.state.arranging.problems)
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        runCurrent()
        val problems = f.state.arranging.problems
        assertTrue("compact problems: $problems", problems.isNotEmpty())
        assertFalse(f.state.arranging.own)
    }

    @Test
    fun homeSaysWhenTheLiveScreenDoesNotFitThisDisplayAndStopsWhenItDoes() = runTest {
        val panes = (1..3).map { Pane(PaneId("p$it"), PaneContent.Tile("places")) }
        val doc = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(panes, LayoutNode.Split(Axis.ROW, panes.map { LayoutNode.Leaf(it.id) })),
        )
        val f = HomeFixture(this, openStore = { OpenedStore(InMemoryScreenStore(doc, Clock { 0L }), null) })
        f.controller.start()
        runCurrent()
        assertEquals(emptyList<String>(), f.state.displayProblems)

        // The window became the 800 dp compact size (a rotation, split screen, a smaller device).
        f.send(ShellIntent.ProfileChanged(DisplayProfiles.COMPACT.copy(name = "This device")))
        runCurrent()
        val problems = f.state.displayProblems
        assertTrue("problems: $problems", problems.isNotEmpty())
        assertTrue(problems.first(), problems.first().contains("Navigation"))

        f.send(ShellIntent.ProfileChanged(DisplayProfiles.TABLET))
        runCurrent()
        assertEquals(emptyList<String>(), f.state.displayProblems)
    }

    private val wideCar = DisplayProfile("Car display", 1920, 720, 160)
    private val portraitCar = DisplayProfile("Car display", 768, 1024, 160)
    private val divider = DividerRef(emptyList(), 0)

    private fun TestScope.editingCar(car: DisplayProfile): Pair<HomeFixture, InMemoryScreenStore> {
        val store = InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 0L })
        val f = HomeFixture(this, openStore = { OpenedStore(store, null) })
        f.controller.start()
        f.connectCar(car)
        f.send(ShellIntent.EditCar(car))
        runCurrent()
        assertTrue(f.state.editingOn(onCar = false))
        return f to store
    }

    private fun HomeFixture.first(on: DisplayProfile) =
        LayoutSolver().solve(state.document!!, on).pane(PaneId("p1"))!!.boundsDp

    @Test
    fun editsForTheConnectedCarArePlannedAtItsOwnSizeOnItsOwnArrangement() = runTest {
        val (f, _) = editingCar(wideCar)
        assertEquals(ArrangeTarget.CONNECTED_CAR, f.state.arranging.target)
        assertEquals(wideCar, f.state.arranging.profile)
        val before = f.state.document!!
        val width = f.first(wideCar).width
        f.send(EditIntent.MoveDivider(divider, 100.0, before.revision))
        runCurrent()
        // 100 dp on this car: on the wide preset the same drag would have moved it half as far again.
        assertEquals(width + 100.0, f.first(wideCar).width, 0.01)
        assertEquals(before.layout.compact, f.state.document!!.layout.compact)
        assertEquals(before.layout.portrait, f.state.document!!.layout.portrait)
    }

    @Test
    fun aPortraitCarIsArrangedAsPortraitFromALandscapePhone() = runTest {
        val (f, _) = editingCar(portraitCar)
        assertEquals(portraitCar, f.state.arranging.profile)
        assertEquals(DisplayShape.PORTRAIT, f.state.arranging.shape)
        val before = f.state.document!!
        val height = f.first(portraitCar).height
        f.send(EditIntent.MoveDivider(divider, 60.0, before.revision))
        runCurrent()
        assertEquals(height + 60.0, f.first(portraitCar).height, 0.01)
        assertEquals(before.layout.wide, f.state.document!!.layout.wide)
    }

    @Test
    fun whatWasOnItsWayWhenTheCarWentIsDeclinedNotPlannedOnThePhone() = runTest {
        val (f, store) = editingCar(wideCar)
        f.send(EditIntent.DockPane(PaneId("p3"), Side.START))
        runCurrent()
        val kept = f.state.document!!

        // The car goes first; the drop, a new window and a tap are handled after it, some before Home is told.
        f.car = null
        f.send(
            EditIntent.DockPane(PaneId("p2"), Side.START),
            AppPaneIntent.Host(onCar = false),
            EditIntent.SwapPanes(PaneId("p1"), PaneId("p2")),
            EditIntent.AddWindow,
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
            SurfaceIntent.PaneTapped(PaneId("p1"), 5.0, 5.0),
            ShellIntent.OwnArrangement(own = false),
        )
        runCurrent()
        assertEquals(kept, f.state.document)
        assertEquals(kept, f.controller.carEditor!!.live)
        assertNull(f.state.sheet)
        assertEquals(HomeController.CAR_GONE, f.state.notice!!.detail)
        assertTrue(f.state.arranging.lost)
        assertEquals("still drawn as it was", wideCar, f.state.arranging.profile)

        // The layout is the car's and went with it: nothing here changes it, or the phone's instead.
        f.send(CarScreenIntent.Gone, EditIntent.Undo, SurfaceIntent.RailTapped(RailItem.App(Shortcut("a.b"))))
        runCurrent()
        assertEquals(kept, f.state.document)
        assertFalse(f.state.undoAvailable)
        assertEquals(DefaultScreens.builtIn().layout, store.read().head.document.layout)

        // The same car comes back: editing goes on where it was.
        f.connectCar(wideCar)
        runCurrent()
        assertFalse(f.state.arranging.lost)
        assertEquals(kept.layout, f.state.document!!.layout)
        f.send(EditIntent.Undo)
        runCurrent()
        assertEquals(DefaultScreens.builtIn().layout, f.state.document!!.layout)
    }

    @Test
    fun aCarThatChangedSizeIsNotEditedUntilItIsPickedAgain() = runTest {
        val (f, _) = editingCar(wideCar)
        val before = f.state.document!!
        // From one size to another without a gap: Home hears nothing, the next edit finds out.
        f.car = portraitCar
        f.send(EditIntent.MoveDivider(divider, 100.0, before.revision))
        runCurrent()
        assertEquals(before, f.state.document)
        assertEquals(HomeController.CAR_CHANGED, f.state.notice!!.detail)
        assertTrue(f.state.arranging.lost)
        assertEquals(portraitCar, f.state.arranging.connected)

        f.send(ShellIntent.ArrangeFor(ArrangeTarget.CONNECTED_CAR))
        f.send(EditIntent.MoveDivider(divider, 60.0, before.revision))
        runCurrent()
        assertEquals(portraitCar, f.state.arranging.profile)
        assertNotEquals(before.layout.portrait, f.state.document!!.layout.portrait)
        assertEquals(before.layout.wide, f.state.document!!.layout.wide)
    }

    @Test
    fun aDragPreviewForACarThatWentIsTakenBackNotSavedByDone() = runTest {
        val (f, _) = editingCar(wideCar)
        val before = f.state.document!!.layout
        f.send(SurfaceIntent.DividerDragged(divider, 40.0))
        runCurrent()
        assertTrue(f.state.unsaved)
        f.car = null
        f.send(SurfaceIntent.DividerReleased, ShellIntent.ExitEdit)
        runCurrent()
        assertFalse(f.state.editing)
        assertEquals(before, f.controller.carEditor!!.saved.layout)

        // The same when Home hears first that the car is gone.
        f.connectCar(wideCar)
        f.send(ShellIntent.EditCar(wideCar), SurfaceIntent.DividerDragged(divider, 40.0))
        f.disconnectCar()
        f.connectCar(wideCar)
        runCurrent()
        assertEquals(before, f.onCar.document!!.layout)
    }

    @Test
    fun thePresetsStayAndTheConnectedCarIsOfferedOnlyWhileThereIsOne() = runTest {
        val (f, _) = editing()
        val always = listOf(ArrangeTarget.THIS_PHONE, ArrangeTarget.WIDE_CAR, ArrangeTarget.COMPACT_CAR)
        assertEquals(always, f.state.arranging.targets)
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.CONNECTED_CAR))
        runCurrent()
        assertEquals(ArrangeTarget.THIS_PHONE, f.state.arranging.target)
        assertEquals(HomeController.CAR_GONE, f.state.notice!!.detail)

        f.connectCar(wideCar)
        runCurrent()
        assertTrue(ArrangeTarget.CONNECTED_CAR in f.state.arranging.targets)
        // A preset does not depend on the car: it is still edited after the car goes.
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        f.disconnectCar()
        f.send(EditIntent.SwapPanes(PaneId("p1"), PaneId("p2")))
        runCurrent()
        assertEquals(always, f.state.arranging.targets)
        assertFalse(f.state.arranging.lost)
        assertNotEquals(DefaultScreens.builtIn().layout.compact, f.state.document!!.layout.compact)
    }

    @Test
    fun railTapsWhileArrangingStayOnThePhone() = runTest {
        val (f, _) = editing()
        var seen: Boolean? = null
        f.controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) {
                seen = onCar
            }
        }
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.WIDE_CAR))
        f.send(SurfaceIntent.RailTapped(dev.quantumbagel.autobahn.core.screen.RailItem.Talk))
        runCurrent()
        assertEquals(false, seen)
    }
}
