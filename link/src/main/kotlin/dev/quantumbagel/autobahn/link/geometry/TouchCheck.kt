// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.geometry

import kotlin.math.hypot

/** A place on the picture, in UI pixels. */
data class UiPoint(val x: Double, val y: Double) {
    internal fun to(other: UiPoint): Double = hypot(x - other.x, y - other.y)
}

/**
 * What taps on known marks say about a car's touch coordinates. The taps must have been read as
 * [TouchConvention.SHOWN_AREA]: that reading never cuts a touch off at the picture's edge, so the other one can be
 * worked out from it.
 */
object TouchCheck {
    /** Where a touch read as [TouchConvention.SHOWN_AREA] at [seen] lands when the touchscreen spans the whole frame. */
    fun asFullFrame(placement: PicturePlacement, seen: UiPoint): UiPoint {
        val picture = placement.picture
        return UiPoint(
            seen.x * (placement.frame.width - 1) / (picture.width - 1) - picture.x,
            seen.y * (placement.frame.height - 1) / (picture.height - 1) - picture.y,
        )
    }

    /**
     * The convention under which [taps] land on their [marks], or null when neither puts every tap within [tolerance]
     * pixels. [current] is kept unless the other one is closer by more than an eighth of [tolerance] on average, so an
     * unsteady finger changes nothing in a car whose margins are too small to tell the two apart.
     */
    fun judge(
        placement: PicturePlacement,
        marks: List<UiPoint>,
        taps: List<UiPoint>,
        tolerance: Double,
        current: TouchConvention,
    ): TouchConvention? {
        require(marks.isNotEmpty() && marks.size == taps.size) { "one tap per mark" }
        val misses = mapOf(
            TouchConvention.SHOWN_AREA to marks.zip(taps) { mark, tap -> mark.to(tap) },
            TouchConvention.FULL_FRAME to marks.zip(taps) { mark, tap -> mark.to(asFullFrame(placement, tap)) },
        )
        val closest = misses.minBy { it.value.average() }.key
        val gain = misses.getValue(current).average() - misses.getValue(closest).average()
        val chosen = if (gain > tolerance / 8) closest else current
        return chosen.takeIf { misses.getValue(it).max() <= tolerance }
    }
}
