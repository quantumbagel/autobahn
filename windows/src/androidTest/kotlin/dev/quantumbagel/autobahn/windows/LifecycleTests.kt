// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private fun companionRunning(): Boolean =
    Harness.shell("ps -A -o NAME").lines().any { it.trim() == Wire.PROCESS_NAME }

/** Run in its own instrumentation, with a companion running: it is ended from outside mid-session. */
@RunWith(AndroidJUnit4::class)
class J_CompanionLostTest {
    @Test
    fun companionStoppedMidSession() {
        val name = "J_CompanionLost"
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            Harness.onMain {
                activity.specs += PaneSpec(
                    12,
                    1,
                    PaneTarget(PROBE, PROBE_EMBEDDABLE),
                    Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
                )
            }
            val view = { activity.paneView(12) }
            Harness.awaitInteractive(view, "probe")
            // What the turn-off section offers from a computer (here through the instrumentation's shell identity).
            val out = Harness.shell("pkill ${Wire.PROCESS_NAME}")
            observe(name, "pkill output", out.trim())
            Harness.await("host reports Lost", 5000) { Harness.host.mode.value is ModeState.Lost }
            Harness.awaitState(view, "pane failed", 5000) { it is PaneState.Failed }
            val mode = Harness.host.mode.value
            val pane = Harness.onMain { view()!!.paneState }
            observe(name, "mode", mode)
            observe(name, "paneState", pane)
            observe(name, "placeholder", Harness.onMain { view()!!.placeholderMessage })
            assertTrue((mode as ModeState.Lost).reason is LostReason.CompanionStopped)
            assertTrue((pane as PaneState.Failed).reason.isNotBlank())
            assertEquals(
                Harness.context.getString(R.string.windows_pane_needs_restart),
                Harness.onMain { view()!!.placeholderMessage }?.toString()
            )
            assertFalse("the companion process is gone", companionRunning())
            SystemClock.sleep(500)
            assertFalse("the app did not crash", activity.isDestroyed)
        } finally {
            scenario.close()
        }
    }
}

/** Run in its own instrumentation, with a companion running: the app's Turn off. */
@RunWith(AndroidJUnit4::class)
class K_TurnOffTest {
    @Test
    fun stopCompanionTurnsTheModeOff() {
        val name = "K_TurnOff"
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            Harness.onMain {
                activity.specs += PaneSpec(
                    13,
                    1,
                    PaneTarget(PROBE, PROBE_EMBEDDABLE),
                    Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
                )
            }
            val view = { activity.paneView(13) }
            Harness.awaitInteractive(view, "probe")
            Harness.host.stopCompanion()
            Harness.await("mode Off") { Harness.host.mode.value == ModeState.Off }
            Harness.await("companion process ended", 5000) { !companionRunning() }
            Harness.await("placeholder shows off") {
                Harness.onMain { view()!!.placeholderMessage }
                    ?.toString() == Harness.context.getString(R.string.windows_pane_off)
            }
            observe(name, "mode", Harness.host.mode.value)
            observe(name, "paneState", Harness.onMain { view()!!.paneState })
            observe(name, "companionRunning", companionRunning())
            val probeTask = Diag.shell("dumpsys activity activities") { lines ->
                lines.count { it.contains("$PROBE/") && it.contains("ActivityRecord") }
            }
            observe(name, "probe activity records left (dumpsys, observation only)", probeTask)
        } finally {
            scenario.close()
        }
    }
}

/**
 * Run after reinstalling this APK while an older companion still runs. Since 2026-12-19 the companion watches its
 * app's installation and ends itself when the APK it was started from is replaced (`InstallCheck`), whether or not the
 * app is opened; the app's own outdated-companion check remains for a companion that is still there when it starts.
 */
@RunWith(AndroidJUnit4::class)
class L_OutdatedCompanionTest {
    @Test
    fun companionFromBeforeAnUpdateEndsItself() {
        val name = "L_OutdatedCompanion"
        Harness.await("the companion from before the reinstall ended", 10_000) { !companionRunning() }
        observe(name, "companionRunning", companionRunning())
        SystemClock.sleep(1_500)
        val mode = Harness.host.mode.value
        observe(name, "mode", mode)
        // Gone before the app started (Off), or caught by the app's check in the second it took (Lost: outdated).
        assertTrue(
            "$mode",
            mode == ModeState.Off || (mode is ModeState.Lost && mode.reason is LostReason.CompanionOutdated),
        )
        observe(name, "guideCommandToRunNow", Harness.host.guide.command)
    }
}
