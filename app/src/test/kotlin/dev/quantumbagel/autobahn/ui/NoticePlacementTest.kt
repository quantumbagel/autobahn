// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Notice
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.Sheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seen on a tablet: a sheet is a card along the bottom edge, and so was every notice, so "Layout changed, Undo" lay
 * over the sheet's last row (Settings in the Home menu) for as long as it showed.
 */
class NoticePlacementTest {
    @Test
    fun onlyRoutineFeedbackIsRedundantOverTheEditorOrSheetOnItsDisplay() {
        val ui = HomeUiState(DisplayProfiles.WIDE_CAR, notice = Notice(1, NoticeKind.CHANGED))
        assertFalse(NoticePlacement.redundant(ui, onCar = false))
        assertTrue(NoticePlacement.redundant(ui.copy(editing = true), onCar = false))
        val overview = ui.copy(sheet = Sheet.Screens, sheetOnCar = true, notice = Notice(2, NoticeKind.UNDONE))
        assertTrue(NoticePlacement.redundant(overview, onCar = true))
        assertFalse(NoticePlacement.redundant(overview, onCar = false))
        for (kind in listOf(NoticeKind.REJECTED_DRIVING, NoticeKind.SAVE_FAILED, NoticeKind.PANE_FAILED)) {
            assertFalse(NoticePlacement.redundant(overview.copy(notice = Notice(3, kind)), onCar = true))
        }
    }

    @Test
    fun aNoticeNeverSharesAnEdgeWithAnOpenSheet() {
        assertEquals(NoticeEdge.TOP, NoticePlacement.edge(sheetOpen = true))
    }

    @Test
    fun withoutASheetANoticeStaysAlongTheBottom() {
        assertEquals(NoticeEdge.BOTTOM, NoticePlacement.edge(sheetOpen = false))
    }

    @Test
    fun aNoticeKeepsClearOfTheEditBarAlongTheBottom() {
        assertEquals(NoticeEdge.TOP, NoticePlacement.edge(sheetOpen = false, barAlongBottom = true))
        assertEquals(NoticeEdge.BOTTOM, NoticePlacement.edge(sheetOpen = false, barAlongBottom = false))
    }
}
