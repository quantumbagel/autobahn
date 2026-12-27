// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.PaneDisplayParams
import dev.quantumbagel.autobahn.windows.pane.PaneGeometry
import dev.quantumbagel.autobahn.windows.pane.PixelStats
import dev.quantumbagel.autobahn.windows.pane.TouchMapping
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneGeometryTest {
    private val eps = 0.001f

    @Test
    fun withoutInsetsThePaneIsTheDisplay() {
        val g = PaneGeometry(528, 528, PaneDisplayParams())
        assertEquals(528, g.displayWidth)
        assertEquals(264f, g.displayX(264f), eps)
        assertEquals(197f, g.displayY(197f), eps)
    }

    @Test
    fun cornersMapThroughInsets() {
        val g = PaneGeometry(600, 400, PaneDisplayParams(10, 20, 30, 40))
        assertEquals(560, g.contentWidth)
        assertEquals(340, g.contentHeight)
        assertEquals(0f, g.displayX(10f), eps)
        assertEquals(0f, g.displayY(20f), eps)
        assertEquals(559f, g.displayX(569f), eps)
        assertEquals(339f, g.displayY(359f), eps)
        assertTrue(g.contains(10f, 20f))
        assertFalse("in the left inset", g.contains(9f, 100f))
        assertFalse("in the bottom inset", g.contains(100f, 361f))
    }

    @Test
    fun scalesWhenTheDisplayIsSmallerThanThePicture() {
        val g = PaneGeometry(800, 400, PaneDisplayParams(), displayWidth = 400, displayHeight = 200)
        assertEquals(200f, g.displayX(400f), eps)
        assertEquals(100f, g.displayY(200f), eps)
        assertEquals(400f, g.paneX(200f), eps)
    }

    @Test
    fun inverseRoundTrips() {
        val g = PaneGeometry(640, 480, PaneDisplayParams(8, 8, 8, 8))
        for (x in listOf(0f, 1f, 100.5f, 623f)) assertEquals(x, g.displayX(g.paneX(x)), eps)
    }

    @Test
    fun fingersThatSlideOutStayOnTheEdge() {
        val g = PaneGeometry(100, 100, PaneDisplayParams())
        assertEquals(0f, g.displayX(-50f), eps)
        assertEquals(99f, g.displayX(500f), eps)
        assertEquals(0f, g.displayY(Float.NaN), eps)
    }

    @Test
    fun multiTouchKeepsPointerOrderAndMapsEachPointer() {
        val g = PaneGeometry(220, 220, PaneDisplayParams.uniformInset(10))
        val out = TouchMapping.map(
            g,
            floatArrayOf(10f, 110f, 209f),
            floatArrayOf(10f, 60f, 209f),
            floatArrayOf(1f, 2f, -1f),
            floatArrayOf(0.1f, 0.2f, 0.3f)
        )
        assertArrayEquals(
            floatArrayOf(0f, 0f, 1f, 0.1f, 100f, 50f, 1f, 0.2f, 199f, 199f, 0f, 0.3f),
            out,
            eps,
        )
    }

    @Test
    fun dpConversionMatchesTheEmulatorsDensity() {
        assertEquals(528, PaneGeometry.dpToPx(480f, 176))
        assertEquals(526, PaneGeometry.dpToPx(478f, 176))
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeInsetsAreRejected() {
        PaneDisplayParams(insetLeft = -1)
    }

    @Test
    fun uniformPixelsHaveNoVariance() {
        assertEquals(0.0, PixelStats.lumaVariance(IntArray(16) { 0xff000000.toInt() }), 1e-9)
        val stripes = IntArray(16) { if (it % 2 == 0) 0xff000000.toInt() else 0xffffffff.toInt() }
        assertTrue(PixelStats.lumaVariance(stripes) > 1000)
    }
}
