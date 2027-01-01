// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState as AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * Scenario 12, App windows on (the companion started with the app's own command): Autobahn's own `:probe` in a pane on
 * the phone (a tap-accuracy and gate check never forwards a tap into a real third-party app such as the owner's Clock),
 * and the debug simulated drive. Touches and Back reach the app whatever the drive is doing: off-trip, at verified Park
 * and while it moves. Counts are `:windows`' own (`AppPaneView.gesturesForwarded` / `gesturesDeclined`).
 */
@RunWith(AndroidJUnit4::class)
class S12_AppPaneGateTest {
    private val name = "S12"

    private fun paneView(activity: Activity): AppPaneView = Device.onMain {
        var found: AppPaneView? = null
        fun walk(v: View) {
            if (v is AppPaneView) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        found!!
    }

    @Test
    fun aHostedAppTakesTouchAndBackWhileTheSimulatedCarMovesAsAtVerifiedPark() {
        Probe.assumeInstalled()
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val c = Device.container.controller
        c.onIntent(EditIntent.Reset)
        val pane = PaneId("p3")
        c.onIntent(EditIntent.ChooseContent(pane, PaneContent.App(Probe.PACKAGE, "probe")))
        Device.await("probe interactive", 30_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }
        val view = paneView(activity)
        val r = Device.paneRect(activity, pane)
        val notices = Collections.synchronizedList(mutableListOf<PaneNotice>())
        val watch = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        watch.launch { Device.container.windows.notices.collect { notices += it } }

        fun counts() = paneView(activity).let { v -> Device.onMain { v.gesturesForwarded to v.gesturesDeclined } }

        fun awaitInteractive() = Device.await(
            "probe interactive before the tap",
            15_000
        ) {
            // Home knows the companion's side. The view also knows whether a picture still covers the app after a resize.
            Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE &&
                    paneView(activity).let { v -> Device.onMain { v.paneState } } is AppState.Interactive
        }

        // A tap may change what the probe shows; the next one waits until the pane is interactive again, so a refusal
        // below can only be the interaction gate.
        fun tap() {
            awaitInteractive()
            // The probe's blue tap region (the buttons are at the bottom: its app-info button would cover the pane).
            Device.tap(r.left + r.width() * 0.5f, r.top + r.height() * 0.4f)
            val v = paneView(activity)
            val slot = Device.home.appPanes[pane]
            observe(
                name, "after tap: view state / seen / notices",
                "${Device.onMain { "${v.paneState} / ${v.gesturesSeen}" }} / ${notices.takeLast(4)}",
            )
            observe(
                name,
                "after tap: view / generation / forwarded / declined / decision",
                "${System.identityHashCode(v)} first=${v === view} / ${slot?.generation} / ${counts()} / " +
                        "${Device.container.deviceMonitor.decision.value}",
            )
        }

        // Off-trip: the app takes the touch.
        val (f0, d0) = counts()
        tap()
        assertEquals("off-trip: forwarded", f0 + 1, counts().first)

        val monitor = Device.container.deviceMonitor
        SystemClock.sleep(3_000)
        observe(
            name,
            "3 s after the off-trip tap: generation / state",
            "${Device.home.appPanes[pane]?.generation} / ${Device.home.appPanes[pane]?.state}"
        )
        assertTrue(Device.developer.drive.start())
        SystemClock.sleep(1_000)
        observe(
            name,
            "1 s after the drive started: generation / state",
            "${Device.home.appPanes[pane]?.generation} / ${Device.home.appPanes[pane]?.state}"
        )
        Device.await("the drive starts parked", 10_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        tap()
        assertEquals("verified Park: forwarded", f0 + 2, counts().first)

        // The car starts moving: the very next touch is forwarded like the ones before it.
        Device.await("driving", 20_000) { monitor.decision.value is DrivingDecision.Driving }
        val movingAt = SystemClock.elapsedRealtime()
        tap()
        val (f1, d1) = counts()
        observe(
            name,
            "first tap after moving, ms after the decision was seen",
            SystemClock.elapsedRealtime() - movingAt
        )
        assertTrue("still restricted after the tap", monitor.decision.value.restricted)
        assertEquals("driving: forwarded", f0 + 3, f1)
        assertEquals("driving: not declined", d0, d1)

        // Back goes to the app too. It leaves the probe's only screen, and an app that is gone from its pane is opened
        // again as a new attempt: that is how its arrival shows. `:windows` counts a declined Back or focus
        // (`inputsDeclined`); nothing else touches the pane meanwhile.
        SystemClock.sleep(500)
        observe(name, "focused app pane before Back", Device.home.focusedApp)
        val declinedBefore = Device.onMain { view.inputsDeclined }
        val attempt = Device.home.appPanes.getValue(pane).generation
        c.onIntent(ShellIntent.Back)
        Device.await("Back reached the app", 15_000) { Device.home.appPanes.getValue(pane).generation > attempt }
        assertEquals("Back not declined", declinedBefore, Device.onMain { view.inputsDeclined })
        observe(name, "WindowHost notices seen", notices.map { it::class.simpleName })

        // Verified Park again: nothing changes for the app. The counts are read again, as the pane was opened again.
        Device.await("parked again", 40_000) { monitor.decision.value is DrivingDecision.VerifiedPark }
        awaitInteractive()
        val (f2, d2) = counts()
        tap()
        val (f3, d3) = counts()
        observe(name, "forwarded / declined at the end", "$f3 / $d3 (started $f0 / $d0)")
        assertEquals("verified Park again: forwarded", f2 + 1, f3)
        assertEquals("verified Park again: not declined", d2, d3)
        Device.developer.drive.stop()
        Device.await("off-trip") { monitor.decision.value == DrivingDecision.OffTrip }
        watch.cancel()
        c.onIntent(EditIntent.Reset)
        scenario.close()
    }
}
