// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import dev.quantumbagel.autobahn.link.timeline.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineReportTest {
    private val marks = listOf(
        Mark.ATTACH to 1_000L,
        Mark.VERSION_REQUEST to 1_040L,
        Mark.FIRST_FRAME_SENT to 1_160L,
        Mark.FIRST_FRAME_ACKNOWLEDGED to 1_190L,
        Mark.FIRST_WORKING_TAP to 1_400L,
    )

    @Test
    fun linesAreRelativeToTheFirstMarkAndToThePreviousOne() {
        assertEquals(
            listOf(
                MarkLine(Mark.ATTACH, 0, 0),
                MarkLine(Mark.VERSION_REQUEST, 40, 40),
                MarkLine(Mark.FIRST_FRAME_SENT, 160, 120),
                MarkLine(Mark.FIRST_FRAME_ACKNOWLEDGED, 190, 30),
                MarkLine(Mark.FIRST_WORKING_TAP, 400, 210),
            ),
            TimelineReport.lines(marks),
        )
        assertTrue(TimelineReport.lines(emptyList()).isEmpty())
    }

    @Test
    fun intervalsAppearOnlyWhenBothMarksWereReached() {
        assertEquals(
            listOf(
                Interval(Mark.ATTACH, Mark.VERSION_REQUEST, 40),
                Interval(Mark.VERSION_REQUEST, Mark.FIRST_FRAME_SENT, 120),
                Interval(Mark.VERSION_REQUEST, Mark.FIRST_FRAME_ACKNOWLEDGED, 150),
                Interval(Mark.FIRST_FRAME_ACKNOWLEDGED, Mark.FIRST_WORKING_TAP, 210),
                Interval(Mark.ATTACH, Mark.FIRST_WORKING_TAP, 400),
            ),
            TimelineReport.intervals(marks),
        )
        assertEquals(
            listOf(Interval(Mark.ATTACH, Mark.VERSION_REQUEST, 40)),
            TimelineReport.intervals(marks.take(2)),
        )
    }
}
