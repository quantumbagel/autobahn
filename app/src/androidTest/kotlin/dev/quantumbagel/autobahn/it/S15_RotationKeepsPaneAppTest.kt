// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.app.UiAutomation
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneState as AppState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Scenario 15, App windows on (the companion started with the app's own command), the probe in a pane of the real
 * `MainActivity`:
 *
 * - t1: the device is rotated (`UiAutomation.setRotation`, restored to what the test found). `MainActivity` handles the
 *   change itself, so the probe keeps its process, its tap count and its attempt (generation), and is interactive again.
 * - t2: the activity is recreated anyway (`ActivityScenario.recreate()`, as a configuration change it does not handle
 *   would): `:windows` keeps the pane for the new activity's view, with the same results.
 * - t3: Settings is opened over Home for a few seconds and left again: the pane is kept out of sight meanwhile.
 * - t4: one layout change shows the probe in another window: the same attempt goes on there.
 *
 * t3 and t4 have not been run on any device yet.
 *
 * The probe's count and process id are read from its own log line (tag `AutobahnProbe`, the app cannot read its
 * provider). Probe app only; no account, no network; only the rotation is changed, and put back.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S15_RotationKeepsPaneAppTest {
    private val name = "S15"
    private val pane = PaneId("p3")
    private val probe = "dev.quantumbagel.autobahn.probe"

    private class ProbeLine(val count: Int, val pid: Int, val displayId: Int, val tapX: Int, val tapY: Int)

    /** The probe's last published state on [displayId] (or any display when -1), from its log. */
    private fun probeLine(displayId: Int = -1): ProbeLine? {
        val lines = Device.shell("logcat -d -v raw -s AutobahnProbe:I").lines().filter { it.startsWith("state ") }
        fun int(l: String, key: String) = Regex("(?:^| )$key=(-?\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull()
        return lines.asReversed().mapNotNull { l ->
            val d = int(l, "displayId") ?: return@mapNotNull null
            if (displayId >= 0 && d != displayId) return@mapNotNull null
            ProbeLine(
                int(l, "count") ?: return@mapNotNull null,
                int(l, "pid") ?: -1,
                d,
                int(l, "tapCenterX") ?: -1,
                int(l, "tapCenterY") ?: -1
            )
        }.firstOrNull()
    }

    private fun paneView(activity: Activity): AppPaneView = Device.onMain {
        var found: AppPaneView? = null
        fun walk(v: View) {
            if (v is AppPaneView) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        found!!
    }

    private fun pid(): String = Device.shell("pidof $probe").trim()

    private fun open(): Pair<androidx.test.core.app.ActivityScenario<dev.quantumbagel.autobahn.MainActivity>, Activity> {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scenario = Device.launch()
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val c = Device.container.controller
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.ChooseContent(pane, PaneContent.App(probe, "Probe")))
        Device.await("probe interactive", 30_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        return scenario to Device.activity(scenario)
    }

    /** Taps the probe's tap region [n] times; returns the count it reached. */
    private fun tapProbe(activity: Activity, n: Int): Int {
        val view = paneView(activity)
        val display = Device.onMain { view.displayId }
        Device.await("the probe's state on display $display") { probeLine(display) != null }
        val start = probeLine(display)!!
        repeat(n) {
            val (x, y) = Device.onMain {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val g = view.geometry
                (loc[0] + g.paneX(start.tapX.toFloat())) to (loc[1] + g.paneY(start.tapY.toFloat()))
            }
            Device.tap(x, y)
        }
        Device.await("$n taps counted", 10_000) { (probeLine(display)?.count ?: -1) >= start.count + n }
        return probeLine(display)!!.count
    }

    private fun check(
        label: String, activity: Activity, generation: Int, pid: String, count: Int, display: Int, pane: PaneId = this.pane,
    ) {
        Device.await(
            "$label: probe interactive again",
            30_000
        ) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        val slot = Device.home.appPanes.getValue(pane)
        val view = paneView(activity)
        val line = probeLine(Device.onMain { view.displayId })
        observe(
            name,
            "$label after",
            "generation ${slot.generation} pid ${pid()} count ${line?.count} display ${Device.onMain { view.displayId }}"
        )
        assertEquals("$label: the same attempt (the app was not started again)", generation, slot.generation)
        assertEquals("$label: the same probe process", pid, pid())
        assertEquals("$label: the same display", display, Device.onMain { view.displayId })
        assertEquals("$label: the probe's count survived", count, line?.count)
        // It still takes taps, once Android's picture of the change no longer covers the app: a tap on that is declined.
        SystemClock.sleep(1_000)
        // Home knows the companion's side. The view also knows whether Autobahn's own cover still hides the app.
        Device.await("$label: settled") {
            Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE &&
                    paneView(activity).let { v -> Device.onMain { v.paneState } } is AppState.Interactive
        }
        assertTrue(tapProbe(activity, 1) >= count + 1)
    }

    @Test
    fun t1_rotatingKeepsTheProbesProcessAndCount() {
        val (scenario, activity) = open()
        val resolver = Device.instrumentation.targetContext.contentResolver
        val autoRotate = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        val rotation = Device.onMain { activity.display?.rotation ?: Surface.ROTATION_0 }
        val kept = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, rotation)
        fun rotationIs(auto: Boolean) = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, -1) == kept &&
                Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, -1) == (if (auto) 1 else 0)

        /** Letting go keeps the angle of that moment, which on a tablet that lies flat is the test's. So the old one comes first. */
        fun restoreRotation() {
            try {
                assertTrue(Device.ui.setRotation(freezeAt(kept)))
                Device.await("the old angle") { rotationIs(auto = false) && Device.onMain { activity.display?.rotation } == kept }
            } finally {
                if (autoRotate) assertTrue(Device.ui.setRotation(UiAutomation.ROTATION_UNFREEZE))
            }
            Device.await("rotation as it was") { rotationIs(autoRotate) }
        }
        try {
            val count = tapProbe(activity, 2)
            val generation = Device.home.appPanes.getValue(pane).generation
            val pid = pid()
            val display = paneView(activity).let { v -> Device.onMain { v.displayId } }
            observe(
                name,
                "t1 before",
                "generation $generation pid $pid count $count display $display rotation $rotation auto $autoRotate"
            )
            assertTrue("the probe runs", pid.isNotBlank())
            val turned =
                if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0
            assertTrue(Device.ui.setRotation(turned))
            Device.await("rotated", 10_000) { Device.onMain { activity.display?.rotation } != rotation }
            assertTrue("handled in place: the same activity", Device.activity(scenario) === activity)
            check("t1", activity, generation, pid, count, display)
        } finally {
            try {
                restoreRotation()
            } finally {
                Device.container.controller.onIntent(EditIntent.Reset)
                scenario.close()
            }
        }
    }

    private fun freezeAt(rotation: Int) = when (rotation) {
        Surface.ROTATION_90 -> UiAutomation.ROTATION_FREEZE_90
        Surface.ROTATION_180 -> UiAutomation.ROTATION_FREEZE_180
        Surface.ROTATION_270 -> UiAutomation.ROTATION_FREEZE_270
        else -> UiAutomation.ROTATION_FREEZE_0
    }

    @Test
    fun t2_aRecreatedActivityKeepsTheProbe() {
        val (scenario, activity) = open()
        try {
            val count = tapProbe(activity, 2)
            val generation = Device.home.appPanes.getValue(pane).generation
            val pid = pid()
            val display = paneView(activity).let { v -> Device.onMain { v.displayId } }
            observe(name, "t2 before", "generation $generation pid $pid count $count display $display")
            scenario.recreate()
            val second = Device.activity(scenario)
            assertTrue("a new activity", second !== activity)
            check("t2", second, generation, pid, count, display)
            observe(name, "t2 reattached", Device.onMain { Device.container.windows.reattached })
        } finally {
            Device.container.controller.onIntent(EditIntent.Reset)
            scenario.close()
        }
    }

    @Test
    fun t3_settingsKeepTheProbeRunning() {
        val (scenario, activity) = open()
        try {
            val count = tapProbe(activity, 2)
            val generation = Device.home.appPanes.getValue(pane).generation
            val pid = pid()
            val display = paneView(activity).let { v -> Device.onMain { v.displayId } }
            Device.onMain { Device.container.phonePages.open(SettingsPage.APP_WINDOWS) }
            Device.await("kept out of sight") { Device.container.windows.keptOutOfSight.value == 1 }
            SystemClock.sleep(5_000)
            repeat(3) {
                if (!Device.onDashboard()) {
                    Device.onMain { (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
                    Device.instrumentation.waitForIdleSync()
                    SystemClock.sleep(600)
                }
            }
            check("t3", activity, generation, pid, count, display)
            assertEquals(0, Device.container.windows.keptOutOfSight.value)
        } finally {
            Device.container.controller.onIntent(EditIntent.Reset)
            scenario.close()
        }
    }

    @Test
    fun t4_anotherWindowOfAnotherLayoutShowsTheSameProbe() {
        val (scenario, activity) = open()
        try {
            val count = tapProbe(activity, 2)
            val generation = Device.home.appPanes.getValue(pane).generation
            val pid = pid()
            val display = paneView(activity).let { v -> Device.onMain { v.displayId } }
            val layout = Device.home.document!!.layout
            val other = layout.panes.first { it.id != pane }
            val app = layout.content(pane)!!
            val moved = layout.copy(panes = layout.panes.map {
                when (it.id) {
                    pane -> it.copy(content = other.content)
                    other.id -> it.copy(content = app)
                    else -> it
                }
            })
            Device.container.controller.onIntent(EditIntent.UseLayout(moved))
            Device.await("in the other window") { Device.home.appPanes[other.id] != null }
            check("t4", activity, generation, pid, count, display, other.id)
        } finally {
            Device.container.controller.onIntent(EditIntent.Reset)
            scenario.close()
        }
    }
}
