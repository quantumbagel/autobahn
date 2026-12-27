// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Vectors from our notes: a 1744×720 picture in a 1920×1080 frame, plus compact 800×480. */
class GeometryTest {
    private val frame = Size(1920, 1080)
    private val visible = ProjectionGeometry.visibleRect(frame, 176, 360)!!
    private val placement = PicturePlacement(frame, visible)

    @Test
    fun visibleRectangleAndPictureCorners() {
        assertEquals(Rect(88, 180, 1744, 720), visible)
        assertEquals(visible, ProjectionGeometry.visibleRect(frame, 176, 360, MarginSplit.CEIL_FIRST))
        assertEquals(88 to 180, placement.uiToFrame(0, 0))
        assertEquals(1831 to 180, placement.uiToFrame(1743, 0))
        assertEquals(88 to 899, placement.uiToFrame(0, 719))
        assertEquals(1831 to 899, placement.uiToFrame(1743, 719))
        assertEquals(1831, visible.right)
        assertEquals(899, visible.bottom)
    }

    @Test
    fun oddMarginsAndRefusals() {
        assertEquals(Rect(0, 0, 800, 479), ProjectionGeometry.visibleRect(Size(800, 480), 0, 1))
        assertEquals(Rect(0, 1, 800, 479), ProjectionGeometry.visibleRect(Size(800, 480), 0, 1, MarginSplit.CEIL_FIRST))
        assertEquals(Rect(0, 1, 800, 477), ProjectionGeometry.visibleRect(Size(800, 480), 0, 3))
        assertEquals(Rect(0, 2, 800, 477), ProjectionGeometry.visibleRect(Size(800, 480), 0, 3, MarginSplit.CEIL_FIRST))
        assertNull(ProjectionGeometry.visibleRect(Size(800, 480), 799, 0))
        assertNull(ProjectionGeometry.visibleRect(Size(800, 480), -1, 0))
        assertNull(ProjectionGeometry.visibleRect(Size(800, 480), 0, 480))
    }

    @Test
    fun aspectFitPlacement() {
        assertEquals(Rect(0, 144, 1920, 792), ProjectionGeometry.fitCentred(Size(1744, 720), frame))
        assertEquals(Rect(0, 96, 1280, 528), ProjectionGeometry.fitCentred(Size(1744, 720), Size(1280, 720)))
        assertNull(ProjectionGeometry.fitCentred(Size(0, 1), frame))
    }

    @Test
    fun touchCaseAIdentityOnAWholePanel() {
        val map = TouchMapper.forFill(placement, visible, Size(1744, 720))
        assertEquals(MappedTouch(0, 0, false), map.map(0, 0))
        assertEquals(MappedTouch(1743, 0, false), map.map(1743, 0))
        assertEquals(MappedTouch(0, 719, false), map.map(0, 719))
        assertEquals(MappedTouch(1743, 719, false), map.map(1743, 719))
        assertEquals(MappedTouch(872, 360, false), map.map(872, 360))
        assertEquals(MappedTouch(1743, 719, true), map.map(1744, 720))
        assertEquals(MappedTouch(0, 0, true), map.map(-5, -1))
    }

    @Test
    fun touchCaseBScaledIntoA1280PanelContentRectangle() {
        val content = ProjectionGeometry.fitCentred(Size(1744, 720), Size(1280, 720))!!
        val map = TouchMapper(frame, visible, visible, Size(1744, 720), content)
        assertEquals(MappedTouch(0, 96, false), map.map(0, 0))
        assertEquals(MappedTouch(1279, 96, false), map.map(1743, 0))
        assertEquals(MappedTouch(0, 623, false), map.map(0, 719))
        assertEquals(MappedTouch(1279, 623, false), map.map(1743, 719))
        assertEquals(MappedTouch(640, 360, false), map.map(872, 360))
        assertEquals(MappedTouch(73, 169, false), map.map(100, 100))
        assertEquals(MappedTouch(1279, 623, true), map.map(1744, 720))
    }

    @Test
    fun fullFrameConventionPutsMarginTouchesOutsideThePicture() {
        val map = TouchMapper.forFill(placement, visible, Size(1920, 1080), TouchConvention.FULL_FRAME)
        assertEquals(MappedTouch(0, 0, false), map.map(88, 180))
        assertEquals(MappedTouch(1743, 719, false), map.map(1831, 899))
        assertEquals(MappedTouch(0, 0, true), map.map(10, 10)) // top-left margin
        assertEquals(MappedTouch(1743, 360, true), map.map(1900, 540)) // right margin
        assertEquals(MappedTouch(500, 719, true), map.map(588, 1000)) // bottom margin
    }

    @Test
    fun compactIsAnIdentity() {
        val f = Size(800, 480)
        val v = ProjectionGeometry.visibleRect(f, 0, 0)!!
        val map = TouchMapper.forFill(PicturePlacement(f, v), v, Size(800, 480))
        for ((x, y) in listOf(0 to 0, 799 to 0, 0 to 479, 799 to 479, 400 to 240)) assertEquals(
            MappedTouch(
                x,
                y,
                false
            ), map.map(x, y)
        )
        assertEquals(MappedTouch(799, 479, true), map.map(800, 480))
    }

    @Test
    fun aSmallerTouchscreenScalesToTheEndsAndIsMonotone() {
        val map = TouchMapper.forFill(placement, visible, Size(1000, 400))
        assertEquals(MappedTouch(0, 0, false), map.map(0, 0))
        assertEquals(MappedTouch(1743, 719, false), map.map(999, 399))
        var last = -1
        for (x in 0 until 1000) {
            val m = map.map(x, 0)
            assertTrue(m.x >= last)
            last = m.x
        }
    }

    @Test
    fun randomShapesStayInsideAndFlagExactlyTheOutside() {
        val rnd = Random(11)
        repeat(300) {
            val f = Size(200 + rnd.nextInt(3000), 200 + rnd.nextInt(2000))
            val v =
                ProjectionGeometry.visibleRect(f, rnd.nextInt(f.width / 2), rnd.nextInt(f.height / 2)) ?: return@repeat
            val t = Size(2 + rnd.nextInt(3000), 2 + rnd.nextInt(2000))
            val map = TouchMapper.forFill(PicturePlacement(f, v), v, t)
            repeat(20) {
                val x = rnd.nextInt(t.width + 20) - 10
                val y = rnd.nextInt(t.height + 20) - 10
                val m = map.map(x, y)
                assertTrue(m.x in 0 until v.width && m.y in 0 until v.height)
                val inRange = x in 0 until t.width && y in 0 until t.height
                assertEquals(!inRange, m.outside)
            }
            assertFalse(map.map(0, 0).outside)
        }
    }
}
