// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.it.Device.observe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

private val TRIP = PaneContent.Tile(BuiltInTiles.TRIP)

private val ScreenLayout.hasTrip: Boolean get() = panes.any { (it.content as? PaneContent.Tile)?.tileId == TRIP.tileId }

/**
 * Scenario 2, by touch: open a window from Apps, Undo, open it again, resize by dragging a line, save as a named layout;
 * then the activity is closed and launched again. [S2b_RestoredAfterForceStopTest] checks the same after the process was
 * force-stopped.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S2_EditRoundTripTest {
    private val name = "S2"

    @Test
    fun t1_openUndoResizeSaveAsAndRelaunch() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val start = Device.home.document!!

        // Apps, then one of the tiles there. The edge takes it back while its Undo is there.
        val trip = Device.string(R.string.tile_trip)
        Device.openFromApps(TRIP, trip)
        Device.await("Trip in a window") { Device.home.document!!.layout.hasTrip }
        assertNotEquals(start.layout, Device.home.document!!.layout)
        Device.tapUndo(activity)
        Device.await("undone") { Device.home.document!!.layout == start.layout }
        observe(name, "after undo equals before opening", true)

        Device.openFromApps(TRIP, trip)
        Device.await("Trip in a window again") { Device.home.document!!.layout.hasTrip }
        observe(name, "after opening", Device.home.document!!.layout.panes.map { "${it.id.value}=${it.content}" })
        Device.screenshot("s2-opened", activity)

        // Resize: drag the first line to the nearest other place it can rest at.
        val before = Device.home.document!!
        val sizes = Device.solved().panes.associate { it.id to it.boundsPx }
        val line = Device.line(activity)
        observe(name, "line", "row=${line.row} at ${line.at}, rests ${line.rests}")
        Device.holdLine(line, line.rests.first())
        Device.await("layout resized and saved on release") {
            Device.home.document!!.layout != before.layout && !Device.home.unsaved
        }
        val resized = Device.solved().panes.associate { it.id to it.boundsPx }
        observe(name, "windows px before/after drag", "$sizes -> $resized")
        assertEquals("the same windows", sizes.keys, resized.keys)
        assertNotEquals(sizes, resized)

        // Save as "Trip" in Settings, Dashboard, Layouts, typing the name.
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_dashboard)
        Device.awaitNode(Device.string(R.string.settings_rail_position))
        Device.scrollToAndTap(activity, Device.string(R.string.dashboard_layouts))
        Device.awaitNode(Device.string(R.string.layouts_save))
        Device.screenshot("s2-layouts", activity)
        Device.scrollToAndTap(activity, Device.string(R.string.layouts_save))
        Device.awaitNode(Device.string(R.string.save_as_title))
        Device.tapNode(Device.string(R.string.save_as_label))
        Device.type("Trip")
        // Wait for the IME/taskbar transition before using screen coordinates. During that transition
        // the accessibility tree can temporarily omit Save, and the dialog moves up for the keyboard.
        Device.awaitNode("Trip")
        Device.ui.waitForIdle(300, 4_000)
        val save = Device.awaitStill(Device.string(R.string.action_save))
        Device.tap(save.exactCenterX(), save.exactCenterY())
        Device.await("named screen Trip") { "Trip" in Device.home.namedScreens && Device.home.document!!.activeScreen == "Trip" }
        val saved = Device.home.document!!
        observe(name, "named screens", Device.home.namedScreens)
        File(Device.instrumentation.targetContext.filesDir, "it-expected-layout.txt").writeText(saved.layout.toString())

        // Close the activity and launch it again: the same layout and screen, from disk.
        scenario.close()
        val again = Device.launch()
        Device.await("Home ready again") { Device.home.ready && Device.home.document != null }
        assertEquals(saved.layout, Device.home.document!!.layout)
        assertEquals("Trip", Device.home.document!!.activeScreen)
        assertTrue("Trip" in Device.home.namedScreens)
        observe(name, "relaunched activity restored", true)
        again.close()
    }
}

/**
 * Run as its own instrumentation after `adb shell am force-stop dev.quantumbagel.autobahn` (Autobahn's own package: the
 * only one a run ever stops): a new process restores the layout and the named screen. Run it straight after S2, before
 * anything else changes the screens.
 */
@RunWith(AndroidJUnit4::class)
class S2b_RestoredAfterForceStopTest {
    @Test
    fun theLayoutAndTheNamedScreenComeBackInANewProcess() {
        val expected = File(Device.instrumentation.targetContext.filesDir, "it-expected-layout.txt").readText()
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val doc = Device.home.document!!
        observe("S2b", "process id", android.os.Process.myPid())
        observe("S2b", "active screen", doc.activeScreen)
        observe("S2b", "named screens", Device.home.namedScreens)
        observe("S2b", "connectivity (diagnostic)", Device.diag("dumpsys connectivity") { l -> l.firstOrNull { it.contains("Active default network") }?.trim() })
        assertEquals(expected, doc.layout.toString())
        assertEquals("Trip", doc.activeScreen)
        assertTrue("Trip" in Device.home.namedScreens)
        assertTrue("the window that was opened is there", doc.layout.hasTrip)
        scenario.close()
    }
}
