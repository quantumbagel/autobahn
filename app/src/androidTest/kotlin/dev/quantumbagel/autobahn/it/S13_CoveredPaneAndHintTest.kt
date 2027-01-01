// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Scenario 13, App windows on (the companion started with the app's own command), an app in a pane on the phone:
 *
 * - t1: the app opens another screen by itself: Autobahn's own `:probe` opens its app-info page when its "Open own app
 *   info" button (the bottom-most control of the probe) is tapped, a deterministic stand-in that works on any device. The
 *   pane keeps the same attempt and the same process, says "This app opened another screen" with Back, and Back returns
 *   to that same app. [t1c] is the same with AOSP DeskClock's notification banner; it runs only when the resolved Clock
 *   is DeskClock and `-e matrixTap true` (Samsung Clock has no such banner, and a tap into a real Clock could toggle an
 *   alarm, so it is never tapped otherwise).
 * - t2: with the debug simulated drive moving, a tap on the pane reaches the app (the probe, never a real third-party
 *   app) and the pane shows no declined-input hint.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class S13_CoveredPaneAndHintTest {
    private val name = "S13"
    private val pane = PaneId("p3")

    private fun paneView(activity: Activity): AppPaneView = Device.onMain {
        var found: AppPaneView? = null
        fun walk(v: View) {
            if (v is AppPaneView) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        found!!
    }

    private fun clockPid(): String = Device.shell("pidof $appPackage").trim()

    /** The app under test: the probe, or (t1c) AOSP DeskClock. */
    private var appPackage = Probe.PACKAGE
    private var appLabel = "probe"

    private fun openClock(): Pair<androidx.test.core.app.ActivityScenario<dev.quantumbagel.autobahn.MainActivity>, Activity> {
        if (appPackage == Probe.PACKAGE) Probe.assumeInstalled()
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val c = Device.container.controller
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.ChooseContent(pane, PaneContent.App(appPackage, appLabel)))
        Device.await("Clock interactive", 30_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        // On an upright phone the message with its Undo lies over the foot of the app.
        Device.await("no message over the app", 20_000) { Device.home.notice == null }
        return scenario to activity
    }

    /**
     * Makes the app open another screen until the app reports the pane covered; true if it did. The probe: taps on its
     * bottom button (a point measured from the pane's bottom edge in dp, so it holds on any display). DeskClock (t1c
     * only): where its notification banner sits.
     */
    private fun tapUntilCovered(r: Rect): Boolean {
        SystemClock.sleep(2_000)
        val points = if (appPackage == Probe.PACKAGE) {
            listOf(28f, 40f, 24f, 56f).map { 0.5f to (r.height() - Device.dp(it)) / r.height() }
        } else {
            listOf(0.875f to 0.94f, 0.625f to 0.94f, 0.875f to 0.88f, 0.5f to 0.94f, 0.5f to 0.9f)
        }
        for ((fx, fy) in points) {
            Device.tap(r.left + r.width() * fx, r.top + r.height() * fy)
            val until = SystemClock.uptimeMillis() + 3_000
            while (SystemClock.uptimeMillis() < until) {
                if (Device.home.appPanes[pane]?.covered != null) return true
                SystemClock.sleep(100)
            }
        }
        return false
    }

    @Test
    fun t1c_clockOpeningAnotherScreenKeepsTheSameClockAndBackReturnsToIt() {
        org.junit.Assume.assumeTrue("the Clock variant needs AOSP DeskClock (resolved: ${Device.CLOCK_APP})", Device.clockIsAosp)
        org.junit.Assume.assumeTrue("tapping DeskClock's banner needs -e matrixTap true", ThirdParty.tapsAllowed())
        appPackage = Device.CLOCK_APP
        appLabel = "Clock"
        try {
            t1_body()
        } finally {
            appPackage = Probe.PACKAGE
            appLabel = "probe"
        }
    }

    @Test
    fun t1_theAppOpeningAnotherScreenKeepsTheSameAppAndBackReturnsToIt() = t1_body()

    private fun t1_body() {
        val (scenario, activity) = openClock()
        val r = Device.paneRect(activity, pane)
        val before = Device.home.appPanes.getValue(pane)
        val pid = clockPid()
        val view = paneView(activity)
        val display = Device.onMain { view.displayId }
        observe(name, "t1 before: generation / Clock pid / display", "${before.generation} / $pid / $display")
        assertTrue("the app is running", pid.isNotBlank())

        assertTrue("a tap took Clock to another screen", tapUntilCovered(r))
        val covered = Device.home.appPanes.getValue(pane)
        observe(name, "t1 covered: slot", covered)
        observe(name, "t1 covered: top", Device.onMain { view.topComponent })
        observe(name, "t1 covered: texts in the pane", Device.texts())
        Device.awaitNode(Device.string(R.string.app_pane_covered), within = r)
        assertEquals("the same attempt", before.generation, covered.generation)
        SystemClock.sleep(1_500)
        assertEquals("not relaunched meanwhile", before.generation, Device.home.appPanes.getValue(pane).generation)
        assertEquals("the same Clock process while covered", pid, clockPid())

        // Taps on the covering screen do not reach it; the pane says why, briefly. In a low window the banner's buttons are in the middle.
        Device.tap(r.left + r.width() * 0.08f, r.top + r.height() * 0.65f)
        SystemClock.sleep(700)
        observe(name, "t1 texts after a tap on the covering screen", Device.texts())

        Device.tapNode(Device.string(R.string.app_pane_back), within = r)
        Device.await("Clock on top again", 15_000) {
            Device.home.appPanes[pane]?.let { it.state == PaneState.INTERACTIVE && it.covered == null } == true
        }
        val after = Device.home.appPanes.getValue(pane)
        val pidAfter = clockPid()
        observe(
            name,
            "t1 after Back: generation / Clock pid / display / top",
            "${after.generation} / $pidAfter / ${Device.onMain { view.displayId }} / ${Device.onMain { view.topComponent }}",
        )
        assertEquals("the same attempt after Back", before.generation, after.generation)
        assertEquals("the same Clock process after Back", pid, pidAfter)
        assertEquals("the same display", display, Device.onMain { view.displayId })
        assertNull("the banner is gone", Device.node(Device.string(R.string.app_pane_covered), within = r))
        Device.container.controller.onIntent(EditIntent.Reset)
        scenario.close()
    }

    @Test
    fun t2_aTapWhileTheSimulatedCarMovesReachesTheAppAndShowsNoHintOnThatPane() {
        val (scenario, activity) = openClock()
        val r = Device.paneRect(activity, pane)
        val monitor = Device.container.deviceMonitor
        fun counts() = paneView(activity).let { v ->
            Device.onMain { Triple(v.gesturesForwarded, v.gesturesDeclined, v.inputsDeclined) }
        }

        assertTrue(Device.developer.drive.start())
        Device.await("driving", 30_000) { monitor.decision.value is DrivingDecision.Driving }
        Device.await("Clock interactive", 15_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        val before = counts()
        // The probe's blue tap region, above its buttons: the tap really arrives.
        Device.tap(r.left + r.width() * 0.5f, r.top + r.height() * 0.4f)
        Device.await("the tap was forwarded", 3_000) { counts().first == before.first + 1 }
        SystemClock.sleep(700)
        val after = counts()
        observe(name, "t2 forwarded / declined / inputs declined", "$before -> $after")
        observe(name, "t2 texts after the tap", Device.texts())
        assertTrue("still driving", monitor.decision.value.restricted)
        assertEquals("the tap was not declined", before.second, after.second)
        assertEquals("nothing else was declined", before.third, after.third)
        assertNull("no hint", Device.node(Device.string(R.string.app_pane_declined_not_interactive), within = r))

        Device.developer.drive.stop()
        Device.await("off-trip", 15_000) { monitor.decision.value == DrivingDecision.OffTrip }
        Device.container.controller.onIntent(EditIntent.Reset)
        scenario.close()
    }
}
