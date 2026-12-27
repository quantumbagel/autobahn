// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.ShellIntent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Arranging windows by touch, on the developer test layout (clock, counter, vehicle): a drag only previews until the
 * finger is lifted and is then saved as one change, and a built-in tile is minimized and comes back. Run it parked, on an
 * onboarded device with the companion running. The layout that was there before is put back by Undo.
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
        val before = document
        original = before
        Device.developer.useTestLayout()
        Device.await("the test layout") { document.revision != before.revision }
    }

    @After
    fun putTheLayoutBack() {
        original?.let { before ->
            c.onIntent(ShellIntent.CloseSheet)
            c.onIntent(ShellIntent.ExitEdit)
            Device.await("edit mode closed") { !Device.home.editing }
            // The test layout and what a test left on top of it.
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

    private fun centre(pane: PaneId): Pair<Float, Float> =
        Device.paneRect(activity, pane).let { it.exactCenterX() to it.exactCenterY() }

    private fun swapWith(title: Int) = Device.string(R.string.arrange_swap_with, Device.string(title))

    /** Edit mode by touch; the document it starts from. */
    private fun edit(): ScreenDocument {
        Device.requestEdit()
        Device.awaitEditTools()
        return document
    }

    /** Every saved change takes the next revision, so one more is exactly one change. */
    private fun assertSavedOnce(before: ScreenDocument) {
        SystemClock.sleep(SETTLE_MILLIS)
        assertEquals("one release is one saved change", before.revision + 1, document.revision)
        assertFalse("nothing is left unsaved", Device.home.unsaved)
    }

    private fun undoOnce(before: ScreenDocument) {
        Device.tapNode(Device.string(R.string.action_undo))
        Device.await("one Undo takes it all back") { document.layout == before.layout }
    }

    private fun done() {
        Device.tapNode(Device.string(R.string.action_done))
        Device.await("edit mode closed") { !Device.home.editing }
        Device.awaitDashboard()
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

    /** Select, More, Minimize. */
    private fun minimize(pane: PaneId, before: ScreenDocument) {
        Device.tapPane(activity, pane)
        Device.tapNode(Device.string(R.string.arrange_more))
        Device.awaitNode(Device.string(R.string.arrange_less))
        Device.scrollToAndTap(activity, Device.string(R.string.arrange_minimize))
        Device.await("minimized") { document.layout.minimized == pane }
        assertSavedOnce(before)
        assertNull("a minimized window has no place on screen", Device.solved().pane(pane))
        assertEquals("it is still open", before.layout.content(pane), document.layout.content(pane))
    }

    @Test
    fun aHeldWindowOnlyPreviewsAndLettingGoSavesOneSwap() {
        val before = edit()
        val clock = pane(BuiltInTiles.CLOCK)
        val counter = pane(BuiltInTiles.COUNTER)
        val vehicle = pane(BuiltInTiles.VEHICLE)
        val target = Device.solved().pane(counter)!!.boundsPx
        val (x, y) = centre(clock)
        val (counterX, counterY) = centre(counter)
        val (vehicleX, vehicleY) = centre(vehicle)
        Device.holdDrag(x, y) { moveTo ->
            moveTo(vehicleX, vehicleY)
            Device.awaitNode(swapWith(R.string.tile_vehicle))
            moveTo(counterX, counterY)
            Device.awaitNode(swapWith(R.string.tile_counter))
            assertNull("only the window under the finger is offered", Device.node(swapWith(R.string.tile_vehicle)))
            SystemClock.sleep(SETTLE_MILLIS)
            assertEquals("a held window changes nothing", before, document)
        }
        Device.await("the clock in the counter's place") { Device.solved().pane(clock)?.boundsPx == target }
        assertSavedOnce(before)
        assertNull("the preview is gone", Device.node(swapWith(R.string.tile_counter)))
        undoOnce(before)
        done()
    }

    @Test
    fun aWindowLetGoOverItsOwnPlaceStaysThere() {
        val before = edit()
        val (x, y) = centre(pane(BuiltInTiles.CLOCK))
        val (counterX, counterY) = centre(pane(BuiltInTiles.COUNTER))
        Device.holdDrag(x, y) { moveTo ->
            moveTo(counterX, counterY)
            Device.awaitNode(swapWith(R.string.tile_counter))
            moveTo(x, y)
            Device.awaitNode(Device.string(R.string.arrange_drop_cancel))
        }
        SystemClock.sleep(SETTLE_MILLIS)
        assertEquals("a cancelled drag saves nothing", before, document)
        done()
    }

    @Test
    fun aHeldDividerShowsBothSharesAndLettingGoSavesOneResize() {
        assertNotNull(
            "AppContainer gives its DashboardEnvironment no DividerSpans, so no divider can be moved",
            Device.container.environment.dividers,
        )
        val before = edit()
        val divider = Device.solved().dividers.first()
        val row = divider.axis == Axis.ROW
        val r = Device.screenRect(activity, divider.boundsPx)
        val (x, y) = r.exactCenterX() to r.exactCenterY()
        val far = Device.dp(56f)
        // "Left 55 percent, right 45 percent", whatever the numbers are.
        val words = Device.string(if (row) R.string.arrange_ratio_sides else R.string.arrange_ratio_stacked, 0, 0)
        val shares = Regex(words.split("0").joinToString("""\d+""") { Regex.escape(it) })
        fun shown() = Device.texts().any { shares.containsMatchIn(it) }
        assertFalse("no shares before the drag", shown())
        Device.holdDrag(x, y) { moveTo ->
            moveTo(if (row) x + far else x, if (row) y else y + far)
            Device.await("the shares beside the divider") { shown() }
            SystemClock.sleep(SETTLE_MILLIS)
            assertEquals("a held divider changes nothing", before, document)
        }
        Device.await("resized") { document.layout != before.layout }
        assertSavedOnce(before)
        Device.await("the shares are gone") { !shown() }
        undoOnce(before)
        done()
    }

    @Test
    fun undoBringsBackAMinimizedTileAndDoneReturnsToTheDashboard() {
        val counter = pane(BuiltInTiles.COUNTER)
        val count = tapCounter(counter)
        val before = edit()
        minimize(counter, before)
        undoOnce(before)
        done()
        Device.awaitNode("$count", within = Device.paneRect(activity, counter))
        assertEquals("the restored tile takes taps", count + 1, tapCounter(counter))
    }

    @Test
    fun aMinimizedTileIsRestoredFromAppsInItsPlaceWithItsCount() {
        val counter = pane(BuiltInTiles.COUNTER)
        val count = tapCounter(counter)
        val place = Device.paneRect(activity, counter)
        val before = edit()
        minimize(counter, before)
        done()
        Device.openApps()
        Device.scrollToAndTap(activity, Device.string(R.string.arrange_restore, Device.string(R.string.tile_counter)))
        Device.await("restored, and Apps closed") { document.layout == before.layout && Device.home.sheet == null }
        Device.awaitDashboard()
        assertEquals("back in its own place", place, Device.paneRect(activity, counter))
        Device.awaitNode("$count", within = place)
        assertEquals("the restored tile takes taps", count + 1, tapCounter(counter))
    }

    private companion object {
        /** Longer than a save and the redraw after it. */
        const val SETTLE_MILLIS = 500L
    }
}
