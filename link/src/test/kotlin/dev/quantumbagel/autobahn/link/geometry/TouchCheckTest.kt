// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchCheckTest {
    private val wide = PicturePlacement.fill(Size(1920, 1080), 176, 360)!!
    private val plain = PicturePlacement.fill(Size(800, 480), 0, 0)!!

    private fun marks(p: PicturePlacement): List<UiPoint> {
        val (w, h) = p.uiSize
        return listOf(UiPoint(60.0, 60.0), UiPoint(w - 61.0, 60.0), UiPoint(w - 61.0, h - 61.0), UiPoint(60.0, h - 61.0))
    }

    /** Where a tap on [at] is seen, read as the shown area, in a car whose touchscreen spans the whole frame. */
    private fun fullFrameCar(p: PicturePlacement, at: UiPoint) = UiPoint(
        (at.x + p.picture.x) * (p.picture.width - 1) / (p.frame.width - 1),
        (at.y + p.picture.y) * (p.picture.height - 1) / (p.frame.height - 1),
    )

    private fun judge(p: PicturePlacement, taps: List<UiPoint>, current: TouchConvention) =
        TouchCheck.judge(p, marks(p), taps, tolerance = 72.0, current = current)

    @Test
    fun tapsOnTheMarksMeanTheTouchscreenSpansTheShownArea() {
        for (current in TouchConvention.entries) {
            assertEquals(TouchConvention.SHOWN_AREA, judge(wide, marks(wide), current))
        }
    }

    @Test
    fun tapsPulledInwardsAsAWholeFrameTouchscreenDoesAreRecognised() {
        val taps = marks(wide).map { fullFrameCar(wide, it) }
        for (current in TouchConvention.entries) {
            assertEquals(TouchConvention.FULL_FRAME, judge(wide, taps, current))
        }
    }

    @Test
    fun fingersThatMissByAFewMillimetresDoNotChangeTheAnswer() {
        val miss = listOf(20.0 to -14.0, -18.0 to 9.0, 11.0 to 20.0, -16.0 to -12.0)
        fun shaken(points: List<UiPoint>) = points.zip(miss) { p, (dx, dy) -> UiPoint(p.x + dx, p.y + dy) }
        assertEquals(TouchConvention.SHOWN_AREA, judge(wide, shaken(marks(wide)), TouchConvention.SHOWN_AREA))
        val full = shaken(marks(wide).map { fullFrameCar(wide, it) })
        assertEquals(TouchConvention.FULL_FRAME, judge(wide, full, TouchConvention.SHOWN_AREA))
    }

    @Test
    fun withoutMarginsNothingIsChangedBecauseBothReadingsAreTheSame() {
        for (current in TouchConvention.entries) assertEquals(current, judge(plain, marks(plain), current))
    }

    @Test
    fun aSmallMarginNeverFlipsTheSetting() {
        val narrow = PicturePlacement.fill(Size(800, 480), 0, 10)!!
        val taps = marks(narrow).map { fullFrameCar(narrow, it) }
        assertEquals(TouchConvention.SHOWN_AREA, judge(narrow, taps, TouchConvention.SHOWN_AREA))
    }

    @Test
    fun mirroredTouchOrOneWildTapFitsNeither() {
        val mirrored = marks(wide).map { UiPoint(wide.uiSize.width - 1 - it.x, it.y) }
        assertNull(judge(wide, mirrored, TouchConvention.SHOWN_AREA))
        val wild = marks(wide).toMutableList().also { it[2] = UiPoint(800.0, 300.0) }
        assertNull(judge(wide, wild, TouchConvention.SHOWN_AREA))
    }
}
