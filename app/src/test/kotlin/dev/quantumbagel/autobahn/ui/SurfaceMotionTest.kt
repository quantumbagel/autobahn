// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.StarterLayout
import dev.quantumbagel.autobahn.core.screen.StarterLayouts
import kotlin.math.hypot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where sheets and Talk sit beside the rail, and what their movement may and may not do. */
class SurfaceMotionTest {
    private val docks = DockPosition.entries + null
    private val bar = Size(472f, 92f)
    private val detail = Size(472f, 420f)

    @Test
    fun surfacesOpenInTheCornerNearestHomeInEveryLanguage() {
        val document = StarterLayouts.document(StarterLayout.MEDIA_VEHICLE)
        for (profile in DisplayProfiles.ALL) for (dock in DockPosition.entries) {
            val railed = document.copy(rail = document.rail.copy(dock = dock, autoDock = false))
            val solved = LayoutSolver().solve(railed, profile)
            val home = solved.rail.items.single { it.item == RailItem.Home }.boundsDp
            val area = solved.contentDp
            val nearest = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).minBy { (x, y) ->
                hypot(
                    area.x + x * area.width - (home.x + home.width / 2),
                    area.y + y * area.height - (home.y + home.height / 2),
                )
            }
            for (direction in LayoutDirection.entries) {
                val at = homeCorner(dock).align(IntSize.Zero, IntSize(1, 1), direction)
                assertEquals("$dock on ${profile.name}, $direction", nearest, at.x to at.y)
            }
        }
    }

    @Test
    fun theRailsRoomIsOnTheSideCoreDrawsItOnInEveryLanguage() {
        for (direction in LayoutDirection.entries) for (dock in DockPosition.entries) {
            val room = RailEdge(dock, 112.dp).room()
            val sides = mapOf(
                DockPosition.START to room.calculateLeftPadding(direction),
                DockPosition.END to room.calculateRightPadding(direction),
                DockPosition.TOP to room.calculateTopPadding(),
                DockPosition.BOTTOM to room.calculateBottomPadding(),
            )
            for ((side, padding) in sides) {
                assertEquals("$dock, $direction, $side", if (side == dock) 112.dp else 0.dp, padding)
            }
        }
    }

    @Test
    fun theyLeaveFromTheRailTheyBelongTo() {
        assertEquals(HomePose(-22f, 12f, 0.92f), homePose(DockPosition.START))
        assertEquals(HomePose(22f, 12f, 0.92f), homePose(DockPosition.END))
        assertEquals(HomePose(0f, 30f, 0.94f), homePose(DockPosition.BOTTOM))
        assertEquals(HomePose(0f, -30f, 0.94f), homePose(DockPosition.TOP))
        assertEquals("over Settings, from below", HomePose(0f, 30f, 0.94f), homePose(null))
    }

    @Test
    fun onlyAndroidsAnimationSwitchStopsMovement() {
        assertFalse(surfaceStill(animations = true))
        assertTrue(surfaceStill(animations = false))
    }

    @Test
    fun onlyASheetOverTheBareDashboardTravels() {
        assertEquals(SheetArrival.FROM_HOME, sheetArrival(SheetPlacement.APPS, replaces = false))
        assertEquals(SheetArrival.FROM_HOME, sheetArrival(SheetPlacement.TASK, replaces = false))
        assertEquals(SheetArrival.IN_PLACE, sheetArrival(SheetPlacement.APPS, replaces = true))
        assertEquals(SheetArrival.IN_PLACE, sheetArrival(SheetPlacement.TASK, replaces = true))
        for (replaces in listOf(true, false)) {
            assertEquals(SheetArrival.PAGE, sheetArrival(SheetPlacement.OVERVIEW, replaces))
        }
        assertEquals(listOf(SheetArrival.FROM_HOME), SheetArrival.entries.filter { it.travels })
    }

    @Test
    fun theDashboardNeverLightensBetweenTwoSheets() {
        assertEquals(0f, dimming(found = 0f, shown = 0f), 0f)
        for (found in listOf(0f, 0.3f, 1f)) {
            assertEquals(found, dimming(found, shown = 0f), 0f)
            assertEquals(1f, dimming(found, shown = 1f), 0f)
            for (i in 0..10) assertTrue(dimming(found, i / 10f) >= found)
        }
    }

    @Test
    fun talkGrowsAndShrinksWithItsHomeCornerInPlace() {
        for (dock in docks) for ((from, to) in listOf(bar to detail, detail to bar)) {
            val corner = homeCorner(dock)
            assertEquals(from, grownRect(from, to, 0f, corner).size)
            assertEquals(Rect(0f, 0f, to.width, to.height), grownRect(from, to, 1f, corner))
            for (i in 0..10) {
                val rect = grownRect(from, to, i / 10f, corner)
                if (corner.verticalBias > 0f) assertEquals("$dock", to.height, rect.bottom, 0.01f)
                else assertEquals("$dock", 0f, rect.top, 0.01f)
                assertEquals("$dock", 0f, rect.left, 0.01f)
                assertEquals("$dock", to.width, rect.right, 0.01f)
            }
        }
    }

    @Test
    fun minimizingHalfwayStartsFromWhatIsDrawn() {
        val corner = homeCorner(DockPosition.START)
        val drawn = DrawnSize()
        assertEquals("the first form is simply there", bar, SurfaceGrowth(drawn.size, drawn) { 0f }.rect(bar, corner).size)
        val half = SurfaceGrowth(drawn.size, drawn) { 0.5f }.rect(detail, corner).size
        assertEquals(256f, half.height, 0.01f)
        assertEquals(half, SurfaceGrowth(drawn.size, drawn) { 0f }.rect(bar, corner).size)
    }

    @Test
    fun aRestrictionEndsAMovementAtOnceAndItIsNotPlayedAgain() = runTest {
        val frames = Frames()
        withContext(frames) {
            val progress = Animatable(0f)
            val run = launch { progress.settle(still = false, millis = 220) }
            delay(60)
            assertTrue("under way: ${progress.value}", progress.value > 0f && progress.value < 1f)
            run.cancel()
            val before = frames.count
            progress.settle(still = true, millis = 220)
            assertEquals(1f, progress.value, 0f)
            progress.settle(still = false, millis = 220)
            assertEquals("no frame was waited for", before, frames.count)
        }
    }

    @Test
    fun anInterruptedMovementGoesOnFromWhereItIs() = runTest {
        withContext(Frames()) {
            val progress = Animatable(0f)
            val run = launch { progress.settle(still = false, millis = 220) }
            delay(60)
            run.cancel()
            val at = progress.value
            launch { progress.settle(still = false, millis = 220) }
            delay(25)
            assertTrue("$at to ${progress.value}", progress.value >= at)
            delay(400)
            assertEquals(1f, progress.value, 0f)
        }
    }

    /** A frame every 10 ms of the test's virtual time. */
    private class Frames : MonotonicFrameClock {
        var count = 0
            private set

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(10)
            count++
            return onFrame(count * 10_000_000L)
        }
    }
}
