// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.it.Device.observe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * Scenario 2, by touch: replace a pane, resize by dragging a divider, Undo, Save as a named screen; then the activity
 * is closed and launched again. [S2b_RestoredAfterForceStopTest] checks the same after the process was force-stopped.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S2_EditRoundTripTest {
    private val name = "S2"

    @Test
    fun t1_replaceResizeUndoSaveAsAndRelaunch() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val clockPane = Device.paneOf(PaneContent.Tile(BuiltInTiles.CLOCK, mapOf("format" to "system")))

        // Apps → Overview → Edit. Selecting the clock exposes a single action row, not the picker.
        Device.requestEdit()
        Device.awaitEditTools()
        val replace = Device.string(R.string.pane_replace)
        assertNull(Device.node(replace))
        Device.tapPane(activity, clockPane)
        Device.awaitNode(replace)
        Device.screenshot("s2-selected", activity)
        assertNull(Device.home.sheet)
        Device.tapNode(replace)
        Device.await("clock content picker open") { Device.home.sheet == Sheet.ContentPicker(clockPane) }
        Device.scrollToAndTap(activity, Device.string(R.string.pane_empty))
        Device.await("clock pane replaced by Empty") { Device.home.document!!.layout.content(clockPane) == PaneContent.Empty }
        observe(name, "after replace", Device.home.document!!.layout.panes.map { "${it.id.value}=${it.content}" })

        // Resize: drag the first divider along its axis by 56 dp.
        Device.await("back in edit mode") { Device.home.editing && Device.home.sheet == null }
        val before = Device.home.document!!
        val divider = Device.solved().dividers.first()
        val r = Device.screenRect(activity, divider.boundsPx)
        val horizontal = divider.axis == dev.quantumbagel.autobahn.core.screen.Axis.ROW
        val drag = Device.dp(56f)
        val (dx, dy) = if (horizontal) drag to 0f else 0f to drag
        observe(name, "divider", "${divider.ref} axis=${divider.axis} at $r")
        Device.drag(r.exactCenterX(), r.exactCenterY(), r.exactCenterX() + dx, r.exactCenterY() + dy)
        Device.await("layout resized and saved on release") {
            Device.home.document!!.layout != before.layout && !Device.home.unsaved
        }
        val resized = Device.home.document!!
        val oldRect = Device.container.solver.solve(before, Device.home.profile).pane(clockPane)!!.boundsPx
        val newRect = Device.solved().pane(clockPane)!!.boundsPx
        observe(name, "pane ${clockPane.value} px before/after drag", "$oldRect -> $newRect")
        assertNotEquals(oldRect, newRect)

        // Undo from the edit tools: the size goes back.
        Device.tapNode(Device.string(R.string.action_undo))
        Device.await("undone") { Device.home.document!!.layout == before.layout }
        observe(name, "after undo equals before resize", Device.home.document!!.layout == before.layout)
        assertNotEquals(resized.layout, Device.home.document!!.layout)

        // Save as "Trip" from Apps → Overview, typing the name.
        Device.tapNode(Device.string(R.string.action_done))
        Device.await("edit mode closed") { !Device.home.editing }
        Device.openOverview()
        Device.awaitNode(Device.string(R.string.screens_save_as))
        Device.screenshot("s2-overview", activity)
        Device.tapNode(Device.string(R.string.screens_save_as))
        Device.await("Save as") { Device.home.sheet == Sheet.SaveAs }
        Device.tapNode(Device.string(R.string.save_as_label))
        Device.type("Trip")
        // Wait for the IME/taskbar transition before using screen coordinates. During that transition
        // the accessibility tree can temporarily omit Save and a scroll would hit the empty pane instead.
        Device.awaitNode("Trip")
        Device.ui.waitForIdle(300, 4_000)
        assertEquals(Sheet.SaveAs, Device.home.sheet)
        // The sheet stays above the keyboard, which can leave Save below its fold on a short display.
        Device.scrollToAndTap(activity, Device.string(R.string.action_save))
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
        assertEquals(PaneContent.Empty, doc.layout.content(PaneId("p1")))
        scenario.close()
    }
}
