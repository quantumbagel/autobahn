// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.DeclineReason
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.concurrent.CopyOnWriteArrayList

/**
 * "A hosted app opened another screen and was restarted in its pane after some taps": an app in a pane, driven as the
 * app drives `AppPane` (a live
 * gate provider, and a new generation for the pane on every `AppLeft`, as `AppPaneTracker.onEvent` does through
 * `PaneRuntime.appLeft` → RELAUNCH). A tap on Clock's notification banner opens Settings' notification page inside the
 * pane: with the app's rule that `AppLeft` relaunches Clock (new generation, new display, its task removed). With the
 * rule the typed reason allows (relaunch only on [AppLeftReason.CLOSED]) Clock stays, Back returns to it, and taps
 * meanwhile are reported as declined with [DeclineReason.APP_LEFT] on `WindowHost.notices`.
 *
 * Two variants of each test. The probe variant runs on any device: the probe opens its own app-info page from the
 * activity in the pane (`open_app_info`, a denied surface), with no tap into a third-party app. The Clock variant
 * exists only for AOSP DeskClock (its notification banner opens Settings when tapped) and only with `-e matrixTap true`,
 * because a tap into a real Clock can toggle an alarm; Samsung Clock has no such banner and is never tapped.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class W_ClockLeavesTest {
    private val name = "W_ClockLeaves"

    private class Run(
        val activity: PaneTestActivity,
        val target: PaneTarget,
        val relaunchOn: (PaneEvent.AppLeft) -> Boolean,
    ) {
        @Volatile
        var generation = 1
        val lefts = CopyOnWriteArrayList<PaneEvent.AppLeft>()
        val displays = CopyOnWriteArrayList<Int>()
    }

    private val probeTarget = PaneTarget(Harness.PROBE, Harness.PROBE_EMBEDDABLE)

    private fun clockTarget(): PaneTarget {
        assumeTrue("the Clock variant needs AOSP DeskClock (resolved: ${Harness.CLOCK})", Harness.clockIsAosp)
        ThirdParty.assumeTapsAllowed("tapping DeskClock's banner")
        return PaneTarget(Harness.CLOCK)
    }

    private fun open(
        target: PaneTarget,
        relaunchOn: (PaneEvent.AppLeft) -> Boolean,
    ): Pair<androidx.test.core.app.ActivityScenario<PaneTestActivity>, Run> {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val run = Run(activity, target, relaunchOn)
        val rect = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
        activity.eventHook = { e ->
            if (e is PaneEvent.AppLeft && e.paneId == PANE && e.generation == run.generation) {
                run.lefts += e
                if (run.relaunchOn(e)) {
                    // What the app does today: PaneRuntime.appLeft → RELAUNCH → request → a new generation.
                    run.generation++
                    activity.specs.removeAll { it.paneId == PANE }
                    activity.specs += PaneSpec(PANE, run.generation, run.target, rect, gate = { true })
                }
            }
            if (e is PaneEvent.StateChanged && e.paneId == PANE && e.state is PaneState.Attached) {
                run.displays += (e.state as PaneState.Attached).displayId
            }
        }
        Harness.onMain { activity.specs += PaneSpec(PANE, 1, run.target, rect, gate = { true }) }
        Harness.awaitInteractive({ activity.paneView(PANE) }, "Clock", 20_000)
        return scenario to run
    }

    /**
     * Makes the app open another screen by itself until something else is on top of the pane; true if it left. The
     * probe is asked to open its own app-info page; DeskClock (opt-in only) has its banner tapped.
     */
    private fun tapUntilClockLeaves(run: Run): Boolean {
        val v = run.activity.paneView(PANE)!!
        SystemClock.sleep(2_000)
        if (run.target.packageName == Harness.PROBE) {
            val done = Harness.probe("open_app_info").getBoolean("done")
            observe(name, "probe asked to open its app info", done)
            val until = SystemClock.uptimeMillis() + 5_000
            while (SystemClock.uptimeMillis() < until) {
                if (run.lefts.isNotEmpty()) return true
                SystemClock.sleep(100)
            }
            return false
        }
        val g = Harness.geometry(v)
        for ((fx, fy) in listOf(0.875f to 0.94f, 0.625f to 0.94f, 0.875f to 0.88f, 0.5f to 0.94f)) {
            Harness.tapDisplayPoint(v, g.displayWidth * fx, g.displayHeight * fy)
            val until = SystemClock.uptimeMillis() + 3_000
            while (SystemClock.uptimeMillis() < until) {
                if (run.lefts.isNotEmpty()) return true
                SystemClock.sleep(100)
            }
        }
        return false
    }

    private fun close(scenario: androidx.test.core.app.ActivityScenario<PaneTestActivity>, run: Run) {
        run.activity.eventHook = null
        Harness.onMain { run.activity.specs.clear() }
        Harness.await("closed", 8_000) { Harness.counts().displays == 0 }
        scenario.close()
    }

    @Test
    fun t1_theAppsRuleRelaunchesTheProbeWhenItOpensAnotherScreen() = relaunchRule(probeTarget)

    @Test
    fun t1c_theAppsRuleRelaunchesClockWhenItOpensSettings() = relaunchRule(clockTarget())

    @Test
    fun t2_relaunchingOnlyWhenClosedKeepsTheProbeAndBackReturnsToIt() = keptAndBack(probeTarget)

    @Test
    fun t2c_relaunchingOnlyWhenClosedKeepsClockAndBackReturnsToIt() = keptAndBack(clockTarget())

    private fun relaunchRule(target: PaneTarget) {
        val (scenario, run) = open(target) { true }
        try {
            val left = tapUntilClockLeaves(run)
            observe(name, "appRule left", run.lefts.toList())
            assertTrue("the app opened another screen", left)
            Harness.awaitInteractive({ run.activity.paneView(PANE) }, "Clock relaunched", 20_000)
            observe(name, "appRule displays", run.displays.toList())
            observe(name, "appRule generation", run.generation)
            assertEquals(
                "reported as a denied surface over Clock",
                AppLeftReason.DENIED_SURFACE,
                run.lefts.first().reason
            )
            assertEquals("a new generation: Clock restarted", 2, run.generation)
            assertNotEquals("on a new display", run.displays.first(), run.displays.last())
        } finally {
            close(scenario, run)
        }
    }

    private fun keptAndBack(target: PaneTarget) {
        val (scenario, run) = open(target) { it.reason == AppLeftReason.CLOSED }
        val notices = CopyOnWriteArrayList<PaneNotice>()
        val noticeTimes = CopyOnWriteArrayList<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            Harness.host.notices.collect {
                notices += it
                if (it is PaneNotice.InputDeclined) noticeTimes += SystemClock.uptimeMillis()
            }
        }
        try {
            val display = Harness.onMain { run.activity.paneView(PANE)!!.displayId }
            assertTrue("the app opened another screen", tapUntilClockLeaves(run))
            val v = run.activity.paneView(PANE)!!
            observe(name, "kept left", run.lefts.toList())
            observe(name, "kept top", Harness.onMain { v.topComponent })
            // Taps meanwhile go nowhere, and say why (rate-limited: one notice a second, the rest counted).
            repeat(6) {
                Harness.tapDisplayPoint(v, 50f, 50f)
                SystemClock.sleep(150)
            }
            Harness.await("declined taps reported", 3_000) {
                notices.filterIsInstance<PaneNotice.InputDeclined>().sumOf { 1 + it.suppressed } >= 6
            }
            val declined = notices.filterIsInstance<PaneNotice.InputDeclined>()
            observe(name, "declined notices", declined)
            assertTrue(declined.all { it.paneId == PANE && it.reason == DeclineReason.APP_LEFT && it.input == "touch" })
            val gaps = noticeTimes.zipWithNext { a, b -> b - a }
            observe(name, "declined notice gaps ms", gaps)
            assertTrue("at most one a second: $gaps", gaps.all { it >= 990 })
            assertTrue("fewer notices than taps: ${declined.size}", declined.size < 6)

            Harness.onMain { v.back() }
            Harness.awaitInteractive({ run.activity.paneView(PANE) }, "Clock again after Back", 15_000)
            observe(
                name,
                "kept after Back",
                "top ${Harness.onMain { v.topComponent }} display ${Harness.onMain { v.displayId }}"
            )
            assertEquals("not relaunched", 1, run.generation)
            assertEquals("the same display", display, Harness.onMain { v.displayId })
            assertNotNull(run.lefts.firstOrNull())
        } finally {
            scope.cancel()
            close(scenario, run)
        }
    }

    private companion object {
        const val PANE = 81
    }
}
