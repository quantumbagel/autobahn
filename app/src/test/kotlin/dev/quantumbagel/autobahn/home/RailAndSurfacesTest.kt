// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.screen.leaves
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rail's controls and which display owns what is opened from it: a sheet or an edit belongs to the display it was
 * opened from and is drawn only there, Back is one step back, Home leaves everything, and a pinned app opens where
 * the person is looking (never on the phone by surprise from the car display).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RailAndSurfacesTest {
    private val car = DisplayProfiles.WIDE_CAR
    private val music = RailItem.App(Shortcut("com.example.music", "Music"))
    private val p1 = PaneId("p1")
    private val p2 = PaneId("p2")
    private val p3 = PaneId("p3")

    private fun fromCar(intent: HomeIntent) = OnDisplay(car, intent)

    @Test
    fun recentOptionsAndPlacementReturnToTheirActualParents() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val options = Sheet.WindowOptions(LaunchableApp("org.example.maps", "Maps"))
        val path = listOf(Sheet.HomeMenu, Sheet.Screens, Sheet.RecentApps, options, Sheet.PlaceApp("org.example.maps", "Maps"))
        path.forEach { f.send(ShellIntent.OpenSheet(it)) }
        runCurrent()
        for (step in path.reversed()) {
            assertEquals(step, f.state.sheet)
            f.send(SurfaceIntent.RailTapped(RailItem.Back))
            runCurrent()
        }
        assertNull(f.state.sheet)
        f.send(ShellIntent.OpenSheet(options), ShellIntent.Back)
        runCurrent()
        assertNull("a standalone hold does not invent a parent", f.state.sheet)
    }

    @Test
    fun backFollowsTheActualPathOnEachDisplayAndCloseDropsIt() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        runCurrent()
        val home = SurfaceIntent.RailTapped(RailItem.Home)
        val overview = ShellIntent.OpenSheet(Sheet.Screens)
        val save = ShellIntent.OpenSheet(Sheet.SaveAs)
        f.send(home, overview, save)
        f.sendOnCar(home, overview, ShellIntent.OpenSheet(Sheet.RenameLayout("Work")))
        runCurrent()
        assertEquals(Sheet.SaveAs, f.state.sheet)
        assertEquals(Sheet.RenameLayout("Work"), f.onCar.sheet)

        f.send(ShellIntent.Back)
        f.sendOnCar(SurfaceIntent.RailTapped(RailItem.Back))
        runCurrent()
        assertEquals(Sheet.Screens, f.state.sheet)
        assertEquals(Sheet.Screens, f.onCar.sheet)
        f.send(save, ShellIntent.CloseSheet)
        f.sendOnCar(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)
        assertTrue(f.state.sheetParents.isEmpty())
        assertEquals(Sheet.HomeMenu, f.onCar.sheet)

        // Save from the Settings page has no Overview underneath it.
        f.send(save, ShellIntent.Back)
        f.sendOnCar(overview, save, home)
        runCurrent()
        assertNull(f.state.sheet)
        assertNull(f.onCar.sheet)
        assertTrue(f.onCar.sheetParents.isEmpty())
    }

    @Test
    fun editToolsAndPickerSubpagesGoUpWithoutLeavingEditOrChangingContent() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val before = f.state.document
        f.send(ShellIntent.EnterEdit, ShellIntent.OpenSheet(Sheet.EditTools))
        for (page in listOf(Sheet.PinPicker, Sheet.EditingFor, Sheet.Screens)) {
            f.send(ShellIntent.OpenSheet(page), ShellIntent.Back)
            runCurrent()
            assertEquals(Sheet.EditTools, f.state.sheet)
        }
        f.send(ShellIntent.CloseSheet, ShellIntent.OpenSheet(Sheet.ContentPicker(p1)))
        for (page in listOf(Sheet.PickerApps(p1), Sheet.TileSettings(p1, BuiltInTiles.VEHICLE))) {
            f.send(ShellIntent.OpenSheet(page), SurfaceIntent.RailTapped(RailItem.Back))
            runCurrent()
            assertEquals(Sheet.ContentPicker(p1), f.state.sheet)
        }
        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)
        assertTrue(f.state.editing)
        assertEquals(before, f.state.document)
    }

    @Test
    fun aSingleWindowStillOffersPlacementAndBackOnlyReturnsToAppsWhenOpenedThere() = runTest {
        val f = HomeFixture(this, appWindowsOn = true)
        f.controller.start()
        f.send(AppPaneIntent.Mode(true), EditIntent.UseLayout(StarterLayouts.layout(StarterLayout.ONE_APP)))
        runCurrent()
        val before = f.state.document!!
        assertEquals(1, before.layout.panes.size)
        val placement = Sheet.PlaceApp("com.example.music", "Music")
        f.send(SurfaceIntent.RailTapped(RailItem.Home), ShellIntent.OpenApp(placement.packageName, placement.label))
        runCurrent()
        assertEquals(placement, f.state.sheet)
        assertEquals(before, f.state.document)
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheet)
        f.send(ShellIntent.CloseSheet, SurfaceIntent.RailTapped(music))
        runCurrent()
        assertEquals(placement, f.state.sheet)
        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)
        assertEquals(before, f.state.document)
    }

    @Test
    fun aSheetIsDrawnOnlyOnTheDisplayItWasOpenedFrom() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        runCurrent()

        // Home on the phone opens the Home panel on the phone; the car display shows no sheet.
        f.send(SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheetFor(onCar = false))
        assertNull("a phone sheet must not cover the car display", f.onCar.sheetFor(onCar = true))
        assertTrue(f.state.railStatus(talkOpen = false, onCar = false).homeOpen)
        assertFalse(f.onCar.railStatus(talkOpen = false, onCar = true).homeOpen)

        // Back on the car leaves the phone's sheet alone; Back on the phone closes it.
        f.send(fromCar(ShellIntent.Back))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheet)
        f.send(ShellIntent.Back)
        runCurrent()
        assertNull(f.state.sheet)

        // And the other way round.
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Home)))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.onCar.sheetFor(onCar = true))
        assertNull(f.state.sheetFor(onCar = false))
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals("the phone's Back leaves the car's sheet", Sheet.HomeMenu, f.onCar.sheet)
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Back)))
        runCurrent()
        assertNull("the rail's Back on the car closes the car's sheet", f.onCar.sheet)
    }

    @Test
    fun homeTogglesAppsAndReturnsDirectlyFromOverviewOrATemporaryWindow() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val tap = SurfaceIntent.RailTapped(RailItem.Home)
        f.send(tap, ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        assertTrue(f.state.railStatus(talkOpen = false).homeOpen)
        f.send(ShellIntent.Back)
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.state.sheet)
        f.send(tap)
        runCurrent()
        assertNull(f.state.sheet)
        f.send(tap, ShellIntent.OpenSheet(Sheet.Screens), tap)
        runCurrent()
        assertNull(f.state.sheet)
        f.send(ShellIntent.ReturnHome)
        runCurrent()
        assertNull("dismissing a temporary window must not open Apps", f.state.sheet)
        assertTrue(f.state.railStatus(talkOpen = true).talkOpen)
    }

    @Test
    fun holdIsOneTalkPressOnItsOwnDisplayEvenOverApps() = runTest {
        val f = HomeFixture(this)
        val opened = mutableListOf<Boolean>()
        f.controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) { opened += onCar }
        }
        f.controller.start()
        f.connectCar(car)
        runCurrent()
        val hold = SurfaceIntent.RailLongPressed(RailItem.Home)
        f.send(hold, fromCar(SurfaceIntent.RailTapped(RailItem.Home)), fromCar(hold))
        runCurrent()
        assertEquals(listOf(false, true), opened)
        assertNull(f.onCar.sheet)
    }

    @Test
    fun editingControlsBelongToTheDisplayThatEnteredEditMode() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        runCurrent()

        f.send(ShellIntent.EnterEdit)
        runCurrent()
        assertTrue(f.state.editingOn(onCar = false))
        assertFalse("the car display shows no editing controls for a phone edit", f.onCar.editingOn(onCar = true))
        // Home on the car does not end the phone's edit; Home on the phone does.
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Home)), fromCar(ShellIntent.CloseSheet))
        runCurrent()
        assertTrue(f.state.editing)
        f.send(SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertFalse(f.state.editing)

        f.send(fromCar(ShellIntent.EnterEdit))
        runCurrent()
        assertTrue(f.onCar.editingOn(onCar = true))
        assertFalse(f.state.editingOn(onCar = false))
    }

    @Test
    fun aTapOnTheCarDoesNotTouchASwapInProgressOnThePhone() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        f.send(EditIntent.Pin("com.example.music", "Music"), ShellIntent.EnterEdit)
        f.send(SurfaceIntent.PaneControl(p1, PaneAction.SWAP))
        runCurrent()
        val before = f.state.document!!

        // On the car these are an ordinary tap on the counter and on a pin, not the other half of a swap or an unpin.
        f.send(fromCar(SurfaceIntent.PaneTapped(p2, 10.0, 10.0)), fromCar(SurfaceIntent.RailTapped(music)))
        // Two taps that were on their way when the car's own edit ended.
        f.send(fromCar(SurfaceIntent.PaneControl(p3, PaneAction.SWAP)), fromCar(ShellIntent.ExitEdit))
        runCurrent()
        assertEquals(1L, f.counters.count(p2))
        assertEquals(before, f.state.document)
        assertEquals(p1, f.state.swapSource)
        assertTrue(f.state.editingOn(onCar = false))

        f.send(SurfaceIntent.PaneTapped(p3, 10.0, 10.0))
        runCurrent()
        assertNull(f.state.swapSource)
        assertEquals(listOf(p3, p2, p1), f.state.document!!.layout.wide.leaves())
    }

    @Test
    fun oneLayoutIsEditedOnOneDisplayAtATime() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        f.send(fromCar(ShellIntent.EnterEdit), fromCar(ShellIntent.OpenSheet(Sheet.PinPicker)), ShellIntent.EditCar(car))
        runCurrent()
        assertTrue(f.onCar.editing)
        assertEquals(Sheet.PinPicker, f.onCar.sheet)
        assertFalse("the car's layout is being edited on the car", f.state.editing)
        assertEquals(HomeController.EDITING_ON_CAR, f.state.notice!!.detail)

        // The phone's own layout is another one, so both can be edited at once.
        f.send(ShellIntent.EnterEdit, ShellIntent.ArrangeFor(ArrangeTarget.CONNECTED_CAR))
        runCurrent()
        assertTrue(f.state.editing && f.onCar.editing)
        assertEquals(ArrangeTarget.THIS_PHONE, f.state.arranging.target)
        f.send(ShellIntent.ExitEdit)
        runCurrent()
        assertTrue(f.onCar.editing)

        // And the other way round.
        f.send(fromCar(ShellIntent.CloseSheet), fromCar(ShellIntent.ExitEdit), ShellIntent.EditCar(car))
        f.send(fromCar(ShellIntent.EnterEdit), fromCar(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR)))
        runCurrent()
        assertTrue(f.state.editing)
        assertFalse(f.onCar.editing)
        assertEquals(ArrangeTarget.CONNECTED_CAR, f.state.arranging.target)
        assertEquals(HomeController.EDITING_ON_PHONE, f.onCar.notice!!.detail)
    }

    @Test
    fun anEditLeftOpenOnACarThatIsGoneDoesNotLockThePhoneOut() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        f.send(fromCar(ShellIntent.EnterEdit), fromCar(SurfaceIntent.PaneControl(p1, PaneAction.SWAP)))
        runCurrent()
        f.disconnectCar()
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        assertTrue(f.state.editingOn(onCar = false))
        assertNull("the car's half of a swap is not the phone's", f.state.swapSource)
        f.connectCar(car)
        runCurrent()
        assertFalse("nor does it come back with the car", f.onCar.editing)
    }

    @Test
    fun railBackTakesOneStepAndIsDimWhenThereIsNone() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        assertFalse("nothing to go back to on a plain dashboard", f.state.railStatus(talkOpen = false).canGoBack)
        assertTrue("Talk open is a step back", f.state.railStatus(talkOpen = true).canGoBack)

        f.send(ShellIntent.EnterEdit, ShellIntent.OpenSheet(Sheet.Screens))
        runCurrent()
        assertTrue(f.state.railStatus(talkOpen = false).canGoBack)
        // One step: the sheet first, then edit mode.
        f.send(SurfaceIntent.RailTapped(RailItem.Back))
        runCurrent()
        assertNull(f.state.sheet)
        assertTrue(f.state.editing)
        f.send(SurfaceIntent.RailTapped(RailItem.Back))
        runCurrent()
        assertFalse(f.state.editing)
        assertFalse(f.state.railStatus(talkOpen = false).canGoBack)
        // With nothing left, Back does nothing (it never opens anything).
        f.send(SurfaceIntent.RailTapped(RailItem.Back))
        runCurrent()
        assertNull(f.state.sheet)
    }

    @Test
    fun talkTakesThePlaceOfASheetOnItsOwnDisplayOnly() = runTest {
        val f = HomeFixture(this)
        val opened = mutableListOf<Boolean>()
        f.controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) {
                opened += onCar
            }
        }
        f.controller.start()
        f.connectCar(car)
        runCurrent()

        // The Home panel is open on the car: Talk on the phone leaves it, Talk on the car replaces it.
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Home)))
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.onCar.sheet)
        f.send(SurfaceIntent.RailTapped(RailItem.Talk))
        runCurrent()
        assertEquals("the car's panel is the car's", Sheet.HomeMenu, f.onCar.sheet)
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Talk)))
        runCurrent()
        assertNull("no sheet under the Talk panel", f.onCar.sheet)
        assertEquals(listOf(false, true), opened)
    }

    @Test
    fun backAndHomeCloseTalkFirstOnTheirOwnDisplay() = runTest {
        val f = HomeFixture(this)
        val closed = mutableListOf<Boolean>()
        var openOnCar: Boolean? = false
        f.controller.talkHook = object : HomeController.TalkHook {
            override fun talk(onCar: Boolean) = Unit

            override fun close(onCar: Boolean): Boolean {
                if (openOnCar != onCar) return false
                closed += onCar
                openOnCar = null
                return true
            }
        }
        f.controller.start()
        f.connectCar(car)
        runCurrent()

        // Talk is open on the phone: Back on the car does not close it, Back on the phone does and stops there.
        f.send(ShellIntent.EnterEdit)
        f.send(fromCar(SurfaceIntent.RailTapped(RailItem.Back)))
        runCurrent()
        assertEquals(emptyList<Boolean>(), closed)
        f.send(SurfaceIntent.RailTapped(RailItem.Back))
        runCurrent()
        assertEquals(listOf(false), closed)
        assertTrue("closing Talk was the one step; edit mode is still on", f.state.editing)

        // Home closes Talk too, and does not open its panel in the same tap.
        openOnCar = false
        f.send(ShellIntent.ExitEdit, SurfaceIntent.RailTapped(RailItem.Home))
        runCurrent()
        assertEquals(listOf(false, false), closed)
        assertNull(f.state.sheet)
    }

    @Test
    fun cancellingAnAppFromTheCarLauncherReturnsThereWithoutLaunchingOnThePhone() = runTest {
        val f = HomeFixture(this)
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.controller.start()
        f.connectCar(car)
        runCurrent()
        f.sendOnCar(SurfaceIntent.RailTapped(RailItem.Home), ShellIntent.OpenApp("com.example.music", "Music"))
        runCurrent()
        assertEquals(Sheet.OpenOnPhone("com.example.music", "Music"), f.onCar.sheet)
        f.sendOnCar(ShellIntent.Back)
        runCurrent()
        assertEquals(Sheet.HomeMenu, f.onCar.sheet)
        assertNull(f.state.sheet)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun aPinnedAppOnTheCarAsksBeforeOpeningOnThePhoneAndOnThePhoneJustOpens() = runTest {
        val f = HomeFixture(this)
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.controller.start()
        f.connectCar(car)
        runCurrent()

        // On the car display with App windows off: nothing launches until the person confirms.
        f.send(fromCar(SurfaceIntent.RailTapped(music)))
        runCurrent()
        assertEquals(emptyList<HomeEffect>(), effects)
        assertEquals(Sheet.OpenOnPhone("com.example.music", "Music"), f.onCar.sheetFor(onCar = true))
        f.send(fromCar(ShellIntent.LaunchOnPhone("com.example.music", "Music")))
        runCurrent()
        assertEquals(listOf<HomeEffect>(HomeEffect.LaunchApp("com.example.music", "Music")), effects)
        assertNull(f.onCar.sheet)

        // On the phone it is the phone the person is looking at: it opens.
        f.send(SurfaceIntent.RailTapped(music))
        runCurrent()
        assertEquals(2, effects.size)
    }

    @Test
    fun withAppWindowsAPinnedAppOpensInAWindowOfTheDashboardNotOnThePhone() = runTest {
        val f = HomeFixture(this, appWindowsOn = true)
        val effects = mutableListOf<HomeEffect>()
        backgroundScope.launch { f.controller.effects.collect { effects += it } }
        f.controller.start()
        f.connectCar(car)
        runCurrent()
        f.send(AppPaneIntent.Mode(on = true))
        runCurrent()

        // Not in a window yet: the layout is offered to choose one. Nothing is replaced, nothing launches.
        val before = f.onCar.document!!.layout
        f.send(fromCar(SurfaceIntent.RailTapped(music)))
        runCurrent()
        assertEquals(Sheet.PlaceApp("com.example.music", "Music"), f.onCar.sheetFor(onCar = true))
        assertEquals(before, f.onCar.document!!.layout)
        assertEquals(emptyList<HomeEffect>(), effects)

        // Choosing a window puts the app there, through the edit pipeline, and closes the sheet.
        val target = before.panes.first { (it.content as? PaneContent.Tile)?.tileId == BuiltInTiles.COUNTER }.id
        f.send(
            fromCar(
                EditIntent.ChooseContent(
                    target,
                    PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music")
                )
            )
        )
        runCurrent()
        assertNull(f.onCar.sheet)
        assertEquals(
            PaneContent.App("com.example.music", HostingMode.EMBEDDED, "Music"),
            f.onCar.document!!.layout.content(target),
        )
        assertEquals(RailAppState.IN_WINDOW, f.onCar.railStatus(talkOpen = false).apps["com.example.music"])

        // Tapping it again brings that window to the front; once more puts the layout back.
        f.send(fromCar(SurfaceIntent.RailTapped(music)))
        runCurrent()
        assertEquals(target, f.onCar.document!!.fullscreen)
        assertEquals(RailAppState.FRONT, f.onCar.railStatus(talkOpen = false).apps["com.example.music"])
        f.send(fromCar(SurfaceIntent.RailTapped(music)))
        runCurrent()
        assertNull(f.onCar.document!!.fullscreen)
        assertEquals("never launched on the phone", emptyList<HomeEffect>(), effects)
    }

    @Test
    fun addWindowAddsOneEmptyWindowAndOffersWhatToShowInIt() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val before = f.state.document!!.layout.panes.size

        f.send(ShellIntent.EnterEdit, EditIntent.AddWindow)
        runCurrent()
        val panes = f.state.document!!.layout.panes
        assertEquals(before + 1, panes.size)
        val added = panes.last()
        assertEquals(PaneContent.Empty, added.content)
        assertEquals(Sheet.ContentPicker(added.id), f.state.sheet)
        // Undo takes the window away again.
        f.send(ShellIntent.CloseSheet, EditIntent.Undo)
        runCurrent()
        assertEquals(before, f.state.document!!.layout.panes.size)
    }
}
