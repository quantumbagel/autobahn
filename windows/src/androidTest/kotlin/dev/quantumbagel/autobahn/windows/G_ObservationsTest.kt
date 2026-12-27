// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Recorded, not asserted: where the probe's tone is routed, and the screen going off and on.
 *
 * The screen-off test turns the screen off and on again. On a device with a secure keyguard (the owner's tablet, a
 * PIN) the device then locks and `wm dismiss-keyguard` cannot unlock it, so every later test of the run fails. It is
 * therefore skipped on a secure device unless `-e allowScreenOff true`, and then it must be run alone and last
 * (`-e class dev.quantumbagel.autobahn.windows.G_ObservationsTest#t2_screenOffAndOn`); it leaves the device locked.
 */
@RunWith(AndroidJUnit4::class)
class G_ObservationsTest {
    private val name = "G_Observations"

    @Test
    fun t1_toneRoute() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            Harness.onMain {
                activity.specs += PaneSpec(
                    PANE,
                    1,
                    PaneTarget(PROBE, PROBE_EMBEDDABLE),
                    Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
                )
            }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "probe")
            observe(name, "tone request", Harness.probe("play_tone").getBoolean("done"))
            SystemClock.sleep(1500)
            observe(name, "toneRoute (probe in a pane)", Harness.probeState().getString("audioRoute"))
        } finally {
            Harness.onMain { activity.specs.clear() }
            SystemClock.sleep(1000)
            scenario.close()
        }
    }

    @Test
    fun t2_screenOffAndOn() {
        DeviceLock.assumeScreenOffAllowed()
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            Harness.onMain {
                activity.specs += PaneSpec(
                    PANE,
                    1,
                    PaneTarget(PROBE, PROBE_EMBEDDABLE),
                    Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
                )
            }
            val view = { activity.paneView(PANE) }
            Harness.awaitInteractive(view, "probe")
            fun snapshot(label: String) {
                val s = Harness.probeState()
                observe(
                    name,
                    "screen $label",
                    "pane=${Harness.onMain { view()?.paneState }} top=${Harness.onMain { view()?.topComponent }} probeLifecycle=${
                        s.getString("x.lifecycle")
                    } topResumed=${s.getString("x.topResumed")} counts=${Harness.counts()}"
                )
            }
            snapshot("on (before)")

            Harness.shell("input keyevent KEYCODE_SLEEP")
            SystemClock.sleep(3000)
            snapshot("off after 3 s")
            Harness.shell("input keyevent KEYCODE_WAKEUP")
            Harness.shell("wm dismiss-keyguard")
            SystemClock.sleep(1000)
            snapshot("on after 1 s")
            val deadline = SystemClock.uptimeMillis() + 10_000
            var back = false
            while (SystemClock.uptimeMillis() < deadline && !back) {
                SystemClock.sleep(250)
                back =
                    Harness.onMain { view()?.paneState } is dev.quantumbagel.autobahn.windows.pane.PaneState.Interactive
            }
            snapshot("on, waited up to 10 s for interactive (interactive=$back)")
            if (back) {
                val s = Harness.probeState()
                val c = s.getInt("count")
                Harness.tapDisplayPoint(view()!!, s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
                SystemClock.sleep(1000)
                observe(name, "tap after screen on", "count $c -> ${Harness.probeState().getInt("count")}")
            }
        } finally {
            Harness.onMain { activity.specs.clear() }
            SystemClock.sleep(1000)
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 11
    }
}
