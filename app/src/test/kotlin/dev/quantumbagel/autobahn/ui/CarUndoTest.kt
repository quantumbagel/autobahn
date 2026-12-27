// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Notice
import dev.quantumbagel.autobahn.home.NoticeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarUndoTest {
    private val undo = CarUndoState()

    private fun shows(revision: Long, notice: Notice?, undoAvailable: Boolean = true) = undo.follow(
        HomeUiState(
            DisplayProfiles.WIDE_CAR, document = DefaultScreens.builtIn().copy(revision = revision), notice = notice,
            undoAvailable = undoAvailable,
        ),
    )

    private fun change(id: Long, revision: Long) = Notice(id, NoticeKind.CHANGED, offerUndo = true, revision = revision)

    @Test
    fun undoStaysHoweverLongUntilTheNextChange() {
        val first = change(1, revision = 5)
        shows(5, first)
        repeat(1_000) { shows(5, first) }
        assertEquals(first, undo.notice)
        val second = change(2, revision = 6)
        shows(6, second)
        assertEquals("the next change brings its own", second, undo.notice)
    }

    @Test
    fun aChangeThatSaysNothingEndsItBecauseUndoWouldBeAboutThatOne() {
        shows(5, change(1, revision = 5))
        shows(6, change(1, revision = 5))
        assertNull(undo.notice)
        shows(6, change(1, revision = 5))
        assertNull("the old notice does not bring it back", undo.notice)
    }

    @Test
    fun aSentenceAboutSomethingElseLeavesIt() {
        val first = change(1, revision = 5)
        shows(5, first)
        shows(5, Notice(2, NoticeKind.REJECTED_REQUEST, detail = "Nothing is playing."))
        assertEquals(first, undo.notice)
    }

    @Test
    fun aNoticeThatComesBeforeItsLayoutIsKept() {
        val first = change(1, revision = 5)
        shows(4, first, undoAvailable = false)
        assertEquals(first, undo.notice)
        shows(5, first)
        assertEquals(first, undo.notice)
    }

    @Test
    fun usedOrPutAwayItIsGoneForGood() {
        val first = change(1, revision = 5)
        shows(5, first)
        undo.drop()
        shows(5, first)
        assertNull(undo.notice)
        shows(6, change(2, revision = 6))
        shows(6, change(2, revision = 6), undoAvailable = false)
        assertNull("nothing left to undo", undo.notice)
    }

    @Test
    fun anotherCarsLayoutOrNoneEndsIt() {
        shows(5, change(1, revision = 5))
        undo.follow(HomeUiState(DisplayProfiles.WIDE_CAR))
        assertNull(undo.notice)
    }
}
