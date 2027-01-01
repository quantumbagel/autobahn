// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

private val ScreenLayout.hasClock: Boolean get() = panes.any { (it.content as? PaneContent.App)?.packageName == Device.CLOCK_APP }

/**
 * Scenario 2, by touch: open a window from Apps, Undo, open it again, resize by dragging a line;
 * then the activity is closed and launched again. [S2b_RestoredAfterForceStopTest] checks the same after the process was
 * force-stopped.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S2_EditRoundTripTest {
    private val name = "S2"

    @Test
    fun t1_openUndoResizeAndRelaunch() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val start = Device.home.document!!

        // Apps, then one of them. The edge takes it back while its Undo is there.
        Device.openFromApps(Device.clock, Device.CLOCK_LABEL)
        Device.await("Clock in a window") { Device.home.document!!.layout.hasClock }
        assertNotEquals(start.layout, Device.home.document!!.layout)
        Device.tapUndo(activity)
        Device.await("undone") { Device.home.document!!.layout == start.layout }
        observe(name, "after undo equals before opening", true)

        Device.openFromApps(Device.clock, Device.CLOCK_LABEL)
        Device.await("Clock in a window again") { Device.home.document!!.layout.hasClock }
        observe(name, "after opening", Device.home.document!!.layout.panes.map { "${it.id.value}=${it.content}" })
        Device.screenshot("s2-opened", activity)

        // On an upright phone three windows with an app among them have no room to spare. Two do.
        if (Device.lineOrNull(activity) == null) {
            val now = Device.home.document!!
            val other = now.layout.panes.first { it.content !is PaneContent.App }.id
            Device.container.controller.onIntent(EditIntent.TakeOut(other, now.sets.current))
            Device.await("two windows") { Device.home.document!!.layout.let { it.hasClock && it.panes.size == now.layout.panes.size - 1 } }
            // The two glide to their places, and the line between them with them.
            SystemClock.sleep(800)
        }

        // Resize: drag the first line to the nearest other place it can rest at.
        val before = Device.home.document!!
        val sizes = Device.solved().panes.associate { it.id to it.boundsPx }
        val line = Device.line(activity)
        observe(name, "line", "row=${line.row} at ${line.at}, rests ${line.rests}")
        Device.holdLine(line, line.rests.first())
        Device.await("layout resized and saved on release") {
            Device.home.document!!.layout != before.layout
        }
        val resized = Device.solved().panes.associate { it.id to it.boundsPx }
        observe(name, "windows px before/after drag", "$sizes -> $resized")
        assertEquals("the same windows", sizes.keys, resized.keys)
        assertNotEquals(sizes, resized)

        val saved = Device.home.document!!
        File(Device.instrumentation.targetContext.filesDir, "it-expected-layout.txt").writeText(saved.layout.toString())

        // Close the activity and launch it again: the same windows, from disk.
        scenario.close()
        val again = Device.launch()
        Device.await("Home ready again") { Device.home.ready && Device.home.document != null }
        assertEquals(saved.layout, Device.home.document!!.layout)
        observe(name, "relaunched activity restored", true)
        again.close()
    }
}

/**
 * Run as its own instrumentation after `adb shell am force-stop dev.quantumbagel.autobahn` (Autobahn's own package: the
 * only one a run ever stops): a new process restores the windows. Run it straight after S2, before
 * anything else changes the screens.
 */
@RunWith(AndroidJUnit4::class)
class S2b_RestoredAfterForceStopTest {
    @Test
    fun theWindowsComeBackInANewProcess() {
        val expected = File(Device.instrumentation.targetContext.filesDir, "it-expected-layout.txt").readText()
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val doc = Device.home.document!!
        observe("S2b", "process id", android.os.Process.myPid())
        observe("S2b", "connectivity (diagnostic)", Device.diag("dumpsys connectivity") { l -> l.firstOrNull { it.contains("Active default network") }?.trim() })
        assertEquals(expected, doc.layout.toString())
        assertTrue("the window that was opened is there", doc.layout.hasClock)
        scenario.close()
    }
}
