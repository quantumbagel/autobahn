// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Arranging windows by touch, on the layout this suite starts with (clock, counter, vehicle): a line changes nothing until the
 * finger is lifted and is then saved as one change, and a built-in tile is closed or left in another set and comes back.
 * Run it parked, on an onboarded device with the companion running. The layout that was there before is put back by Undo.
 */
@RunWith(AndroidJUnit4::class)
class S21_ArrangeWindowsTest {
    private var scenario: ActivityScenario<MainActivity>? = null
    private var original: ScreenDocument? = null
    private val c get() = Device.container.controller
    private val document get() = Device.home.document!!
    private val activity get() = Device.activity(scenario!!)

    @Before
    fun startFromTheTestLayout() {
        scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        original = document
        Device.reset()
    }

    @After
    fun putTheLayoutBack() {
        original?.let { before ->
            // The reset and what a test left on top of it.
            repeat(4) {
                val now = document
                if (!now.sameContentAs(before)) {
                    c.onIntent(EditIntent.Undo)
                    Device.await("one change undone") { document.revision != now.revision }
                }
            }
            assertEquals("the layout from before the test is back", before.layout, document.layout)
        }
        scenario?.close()
    }

    private fun pane(tile: String): PaneId =
        document.layout.panes.single { (it.content as? PaneContent.Tile)?.tileId == tile }.id

    /** Every saved change takes the next revision, so one more is exactly one change. */
    private fun assertSavedOnce(before: ScreenDocument) {
        SystemClock.sleep(SETTLE_MILLIS)
        assertEquals("one release is one saved change", before.revision + 1, document.revision)
        assertFalse("nothing is left unsaved", Device.home.unsaved)
    }

    private fun undoOnce(before: ScreenDocument) {
        Device.tapUndo(activity)
        Device.await("one Undo takes it all back") { document.layout == before.layout }
    }

    /** A real tap on the counter tile where it is drawn now; the count it then shows. */
    private fun tapCounter(pane: PaneId): Long {
        val now = Device.container.counters.count(pane)
        val next = now + 1
        // The state is there a frame before the picture: tap only what is drawn.
        Device.awaitNode("$now", within = Device.paneRect(activity, pane))
        Device.tapPane(activity, pane)
        Device.await("the counter at $next") { Device.container.counters.count(pane) == next }
        Device.awaitNode("$next", within = Device.paneRect(activity, pane))
        return next
    }

    @Test
    fun aHeldLineChangesNothingAndLettingGoSavesOneResize() {
        val before = document
        val line = Device.line(activity)
        Device.holdLine(line, line.rests.first()) {
            SystemClock.sleep(SETTLE_MILLIS)
            assertEquals("a held line changes nothing", before, document)
        }
        Device.await("resized") { document.layout != before.layout }
        assertSavedOnce(before)
        // The edge's Undo is not for sizes: the line itself goes back to where it was.
        assertNull(Device.home.offer)
        c.onIntent(EditIntent.Undo)
        Device.await("one Undo takes it all back") { document.layout == before.layout }
    }

    @Test
    fun aLineLetGoWhereItWasStaysThere() {
        val before = document
        val line = Device.line(activity)
        val (x, y) = line.at.exactCenterX() to line.at.exactCenterY()
        val far = line.rests.first()
        Device.holdDrag(x, y) { moveTo ->
            moveTo(if (line.row) x + far else x, if (line.row) y else y + far)
            moveTo(x, y)
            SystemClock.sleep(100)
        }
        SystemClock.sleep(SETTLE_MILLIS)
        assertEquals("a line that is back saves nothing", before, document)
    }

    @Test
    fun swappingFromALinesSizesIsOneChangeAndUndoTakesItBack() {
        val before = document
        val places = Device.solved().panes.associate { it.id to it.boundsPx }
        val line = Device.line(activity).at
        Device.tap(line.exactCenterX(), line.exactCenterY())
        val swap = Device.awaitStill(Device.string(R.string.desk_swap_two))
        assertEquals("the drawings alone change nothing", before, document)
        Device.tap(swap.exactCenterX(), swap.exactCenterY())
        Device.await("swapped") { document.layout != before.layout }
        assertEquals("the same windows in other places", places.keys, Device.solved().panes.map { it.id }.toSet())
        assertSavedOnce(before)
        assertNull("the drawings are gone", Device.node(Device.string(R.string.desk_swap_two)))
        undoOnce(before)
    }

    @Test
    fun undoBringsBackAClosedTileWithItsCount() {
        val counter = pane(BuiltInTiles.COUNTER)
        val count = tapCounter(counter)
        val before = document
        Device.openApps()
        Device.tapNode(Device.string(R.string.sets_open))
        val close = Device.awaitStill(Device.string(R.string.sets_app_close, Device.string(R.string.tile_counter)))
        Device.tap(close.exactCenterX(), close.exactCenterY())
        Device.await("closed") { document.openPanes.none { it.id == counter } }
        assertNull("a closed window has no place on screen", Device.solved().pane(counter))
        undoOnce(before)
        Device.closeApps()
        Device.awaitNode("$count", within = Device.paneRect(activity, counter))
        assertEquals("the restored tile takes taps", count + 1, tapCounter(counter))
    }

    @Test
    fun aTileInAnotherSetIsReachedFromAppsInItsPlaceWithItsCount() {
        val counter = pane(BuiltInTiles.COUNTER)
        val count = tapCounter(counter)
        val place = Device.paneRect(activity, counter)
        val before = document
        // New set, then the app it starts with.
        Device.openApps()
        Device.tapNode(Device.string(R.string.sets_new))
        Device.awaitNode(Device.string(R.string.sets_pick))
        val trip = Device.findApp(Device.string(R.string.tile_trip))
        Device.tap(trip.exactCenterX(), trip.exactCenterY())
        Device.await("Trip in a set of its own") {
            (document.layout.panes.singleOrNull()?.content as? PaneContent.Tile)?.tileId == BuiltInTiles.TRIP
        }
        Device.awaitDashboard()
        assertNull("the counter is not on screen", Device.solved().pane(counter))

        Device.openFromApps(before.layout.content(counter)!!, Device.string(R.string.tile_counter))
        Device.await("the set with the counter") { document.layout == before.layout }
        assertEquals("back in its own place", place, Device.paneRect(activity, counter))
        Device.awaitNode("$count", within = place)
        assertEquals("the tile takes taps", count + 1, tapCounter(counter))
    }

    private companion object {
        /** Longer than a save and the redraw after it. */
        const val SETTLE_MILLIS = 500L
    }
}
