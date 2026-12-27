// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Weekend, changed": what is said about it, Update, Revert, and that no change goes without an Undo beside it. */
class ChangedLayoutHomeTest {
    private val p1 = PaneId("p1")
    private val car = DisplayProfiles.WIDE_CAR

    private fun HomeFixture.layout(): ScreenLayout = state.document!!.layout
    private fun HomeFixture.saved(name: String): ScreenLayout = state.savedScreens.first { it.name == name }.layout

    /** "Work" is saved as it is, and "Weekend" is on screen with a window changed since it was saved. */
    private fun TestScope.changedWeekend(): HomeFixture {
        val f = HomeFixture(this)
        f.controller.start()
        f.send(EditIntent.SaveAs("Work"), EditIntent.SaveAs("Weekend"))
        runCurrent()
        assertNull(f.state.changedLayout)
        f.send(EditIntent.ChooseContent(p1, PaneContent.Tile("vehicle")))
        runCurrent()
        assertEquals("Weekend", f.state.changedLayout)
        return f
    }

    @Test
    fun saveAsNewNeverUpdatesAnExistingNameEvenWithDifferentSpacingOrCase() = runTest {
        val f = changedWeekend()
        val saved = f.state.savedScreens
        val live = f.layout()
        f.send(ShellIntent.OpenSheet(Sheet.Screens), ShellIntent.OpenSheet(Sheet.SaveAs))
        f.send(EditIntent.SaveAs(" weekend "), EditIntent.SaveAs("WORK"))
        runCurrent()
        assertEquals(Sheet.SaveAs, f.state.sheet)
        assertEquals(saved, f.state.savedScreens)
        assertEquals("Weekend", f.state.changedLayout)

        f.send(EditIntent.SaveAs("Trip"))
        runCurrent()
        assertNull(f.state.sheet)
        assertTrue(f.state.sheetParents.isEmpty())
        assertTrue(f.state.savedScreens.containsAll(saved))
        assertEquals(live, f.saved("Trip"))
        assertEquals("Trip", f.state.document!!.activeScreen)
        assertNull(f.state.changedLayout)
    }

    @Test
    fun updateSavesWhatIsOnScreenAndItsUndoPutsTheSavedCopyBack() = runTest {
        val f = changedWeekend()
        val before = f.saved("Weekend")
        val live = f.layout()
        f.send(EditIntent.UpdateScreen("Weekend"))
        runCurrent()
        assertNull(f.state.changedLayout)
        assertEquals(live, f.saved("Weekend"))
        val notice = f.state.notice!!
        assertEquals(NoticeKind.UPDATED, notice.kind)
        assertEquals("Weekend", notice.subject)
        assertTrue(notice.offerUndo)

        f.send(notice.undo)
        runCurrent()
        assertEquals(before, f.saved("Weekend"))
        assertEquals("what is on screen stays", live, f.layout())
        assertEquals("Weekend", f.state.changedLayout)
    }

    @Test
    fun revertBringsTheSavedCopyBackAndUndoTheChanges() = runTest {
        val f = changedWeekend()
        val live = f.layout()
        f.send(EditIntent.RevertScreen("Weekend"))
        runCurrent()
        assertEquals(f.saved("Weekend"), f.layout())
        assertNull(f.state.changedLayout)
        val notice = f.state.notice!!
        assertEquals(NoticeKind.REVERTED, notice.kind)
        assertTrue(notice.offerUndo)
        f.send(notice.undo)
        runCurrent()
        assertEquals(live, f.layout())
        assertEquals("Weekend", f.state.changedLayout)
    }

    @Test
    fun switchingAwayFromChangesNamesThemWithAnUndoOnTheCarToo() = runTest {
        val f = changedWeekend()
        val live = f.layout()
        f.connectCar(car)
        f.send(OnDisplay(car, EditIntent.SwitchTo("Work")))
        runCurrent()
        val notice = f.onCar.notice!!
        assertEquals(NoticeKind.SWITCHED, notice.kind)
        assertEquals("Weekend", notice.left)
        assertTrue(notice.offerUndo)
        f.send(OnDisplay(car, notice.undo))
        runCurrent()
        assertEquals(live, f.onCar.document!!.layout)
        assertEquals("Weekend", f.onCar.document!!.activeScreen)
        assertEquals("the phone did not switch", live, f.layout())
    }

    @Test
    fun aSwitchThatLosesNothingSaysNothingAboutChanges() = runTest {
        val f = changedWeekend()
        f.send(EditIntent.UpdateScreen("Weekend"), EditIntent.SwitchTo("Work"))
        runCurrent()
        assertNull(f.state.notice!!.left)

        // Never saved at all: there is no name to say.
        f.send(EditIntent.UseLayout(f.layout().withContent(p1, PaneContent.Empty)), EditIntent.SwitchTo("Weekend"))
        runCurrent()
        assertEquals("", f.state.notice!!.left)
    }

    @Test
    fun aSwitchTheAppMakesOnItsOwnSpeaksUpOnlyWhenItLeavesChangesBehind() = runTest {
        val f = changedWeekend()
        val live = f.layout()
        f.send(SystemEdit(EditIntent.SwitchTo("Work")))
        runCurrent()
        val notice = f.state.notice!!
        assertEquals(NoticeKind.SWITCHED, notice.kind)
        assertEquals("Weekend", notice.left)
        f.send(notice.undo)
        runCurrent()
        assertEquals(live, f.layout())

        f.send(EditIntent.UpdateScreen("Weekend"), ShellIntent.DismissNotice(-1))
        runCurrent()
        val last = f.state.notice!!.id
        f.send(SystemEdit(EditIntent.SwitchTo("Work")))
        runCurrent()
        assertEquals("Work", f.state.document!!.activeScreen)
        assertEquals("no notice", last, f.state.notice!!.id)
    }

    @Test
    fun aLayoutSavedOnTheCarKeepsWhatIsOnScreenAndCanBeRenamedOnThePhone() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        f.connectCar(car)
        f.send(OnDisplay(car, ShellIntent.OpenSheet(Sheet.Screens)))
        f.send(OnDisplay(car, EditIntent.SaveAs("Clock and Counter")))
        runCurrent()
        assertEquals(f.layout(), f.saved("Clock and Counter"))
        assertEquals("Clock and Counter", f.onCar.document!!.activeScreen)
        assertNull("Overview is out of the way", f.onCar.sheet)
        f.send(EditIntent.RenameScreen("Clock and Counter", "Commute"))
        runCurrent()
        assertEquals(listOf("Commute"), f.state.namedScreens)
        assertEquals("Commute", f.onCar.document!!.activeScreen)
    }
}
