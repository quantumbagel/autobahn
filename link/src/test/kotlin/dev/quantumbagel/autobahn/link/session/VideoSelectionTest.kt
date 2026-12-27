// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.session

import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoSelectionTest {
    private val wide = Size(1920, 1080)
    private val compact = Size(800, 480)
    private fun format(index: Int, size: Size, fps: Int, margin: Int = 0) =
        VideoFormat(index, size, fps, margin, 0, 160, PicturePlacement.fill(size, margin, 0)!!, null)

    @Test
    fun fasterRateOnlyBreaksTiesWithinTheChosenDisplayGeometry() {
        val first = format(7, wide, 30)
        val faster = format(5, wide, 60)
        val smaller = format(1, compact, 60)
        val different = format(2, wide, 60, 16)
        val choices = listOf(first, smaller, different)
        assertEquals(first, selectVideoFormat(choices, emptyList()))
        assertEquals(faster, selectVideoFormat(choices + faster, emptyList()))
        assertEquals(smaller, selectVideoFormat(choices + faster, listOf(compact, wide)))
        assertEquals(first, selectVideoFormat(choices + faster.copy(densityDpi = 240), listOf(wide)))
        assertNull(selectVideoFormat(emptyList(), listOf(wide)))
    }
}
