// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Add window from Home: the person's own displays decide, the car presets only warn. */
class AddWindowHomeTest {
    private fun TestScope.home(
        doc: ScreenDocument, profile: DisplayProfile = DisplayProfiles.TABLET, setUp: HomeFixture.() -> Unit = {},
    ): HomeFixture {
        val store = InMemoryScreenStore(doc, Clock { 0L })
        val f = HomeFixture(this, openStore = { OpenedStore(store, null) }, profile = profile)
        f.setUp()
        f.controller.start()
        runCurrent()
        f.send(ShellIntent.EnterEdit)
        runCurrent()
        return f
    }

    private fun HomeFixture.windows() = state.document!!.layout.panes.size

    @Test
    fun everyStarterTakesAWindowOnEveryDisplayAndGoesOnToChoosingWhatItShows() = runTest {
        for (starter in StarterLayout.entries) for (profile in DisplayProfiles.ALL) {
            val f = home(StarterLayouts.document(starter), profile)
            val before = f.windows()
            f.send(EditIntent.AddWindow)
            runCurrent()
            assertEquals("$starter on ${profile.name}: ${f.state.notice}", before + 1, f.windows())
            assertTrue(f.state.sheet is Sheet.ContentPicker)
            assertEquals(emptyList<String>(), f.state.displayProblems)
        }
    }

    @Test
    fun aWarningIsShownOverEditModeWhereRoutineNoticesAreNot() {
        val editing = HomeUiState(DisplayProfiles.TABLET, editing = true, notice = Notice(1, NoticeKind.CHANGED))
        assertTrue(dev.quantumbagel.autobahn.ui.NoticePlacement.redundant(editing, onCar = false))
        val warned = editing.copy(notice = Notice(2, NoticeKind.CHANGED, tooSmallOn = setOf(ArrangeTarget.COMPACT_CAR)))
        assertFalse(dev.quantumbagel.autobahn.ui.NoticePlacement.redundant(warned, onCar = false))
    }

    private val clockAndMedia = StarterLayouts.document(StarterLayout.CLOCK_MEDIA)

    /** Two Places tiles take 568 of the low car's 604 dp, and at 300 dp high nothing goes under a third. */
    private fun TestScope.addThird(setUp: HomeFixture.() -> Unit): HomeFixture {
        val f = home(clockAndMedia, setUp = setUp)
        f.state.document!!.layout.panes.forEach { f.send(EditIntent.ChooseContent(it.id, PaneContent.Tile("places"))) }
        f.send(EditIntent.AddWindow)
        runCurrent()
        return f
    }

    private val lowCar = DisplayProfile("Acme Roadster", 700, 300, 160)

    @Test
    fun aLayoutMustFitItsOwnDisplayAndACarThatConnectedBeforeIsNamed() = runTest {
        val free = addThird {}
        assertEquals(3, free.windows())

        // The phone's layout is not the one on that car: the change is made, with a word about it.
        val f = addThird { knownCars = listOf(lowCar) }
        assertEquals(3, f.windows())
        assertEquals(NoticeKind.CHANGED, f.state.notice!!.kind)
        assertEquals("Acme Roadster", f.state.notice!!.tooSmallFor)

        // On the car itself it is refused, and the car is named.
        val g = home(clockAndMedia)
        g.connectCar(lowCar)
        runCurrent()
        g.onCar.document!!.layout.panes.forEach { g.sendOnCar(EditIntent.ChooseContent(it.id, PaneContent.Tile("places"))) }
        g.sendOnCar(EditIntent.AddWindow)
        runCurrent()
        assertEquals(2, g.onCar.document!!.layout.panes.size)
        val notice = g.onCar.notice!!
        assertEquals(NoticeKind.REJECTED_FIT, notice.kind)
        assertTrue(notice.detail, notice.detail!!.startsWith("No room for another window on Acme Roadster."))
        assertTrue(notice.detail, notice.detail.endsWith("Close Navigation first."))
    }

    @Test
    fun aCarPresetCountsWhileItIsBeingArranged() = runTest {
        val f = home(clockAndMedia)
        f.send(ShellIntent.ArrangeFor(ArrangeTarget.COMPACT_CAR))
        runCurrent()
        assertTrue(DisplayProfiles.COMPACT in f.controller.fitProfiles())
        f.send(ShellIntent.ExitEdit)
        runCurrent()
        assertEquals(listOf(DisplayProfiles.TABLET), f.controller.fitProfiles())
    }
}
