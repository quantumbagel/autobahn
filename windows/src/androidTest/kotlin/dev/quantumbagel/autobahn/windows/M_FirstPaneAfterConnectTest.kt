// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app's situation "right after the companion connected": a pane is on screen, bound, while no companion runs; then
 * the owner starts the companion. The pane's first request races the companion's side of the handshake.
 *
 * Run alone, with `-e companionStartsLater true`, while **no companion runs**: the test binds the pane, reports
 * `READY` (an observation), and waits up to 60 s for the mode to come on; the person (or script) running it starts the
 * companion with the turn-on command at that moment. At the end the test turns the mode off (the app's Turn off), so the
 * next run is again a first connection. Skipped in the ordinary suite.
 */
@RunWith(AndroidJUnit4::class)
class M_FirstPaneAfterConnectTest {
    private val name = "M_FirstPaneAfterConnect"

    @Test
    fun aPaneOnScreenWhenTheCompanionConnectsIsAttachedWithoutAnyRetry() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("needs -e companionStartsLater true", args.getString("companionStartsLater") == "true")
        assumeTrue("needs no companion running at the start", Harness.host.mode.value !is ModeState.On)
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            val view = { activity.paneView(PANE) }
            Harness.await("the pane's placeholder is shown") { Harness.onMain { view()?.placeholderMessage != null } }
            observe(name, "READY", Harness.host.mode.value)
            Harness.awaitOn(60_000)
            val on = SystemClock.uptimeMillis()
            // Generous on purpose: what is measured is whether it attaches at all, and when.
            runCatching { Harness.awaitState(view, "attached", 20_000) { it != null && it != PaneState.Requested } }
            val attachedMs = SystemClock.uptimeMillis() - on
            runCatching { Harness.awaitInteractive(view, "probe", 20_000) }
            val interactiveMs = SystemClock.uptimeMillis() - on
            val states = activity.events.filterIsInstance<PaneEvent.StateChanged>().map { it.state }
            val final = Harness.onMain { view()?.paneState }
            observe(name, "states", states.map { if (it is PaneState.Failed) it else it::class.simpleName })
            observe(name, "final", final)
            observe(name, "msFromOnToLeavingRequested", attachedMs)
            observe(name, "msFromOnToInteractive", interactiveMs)
            observe(name, "launchRequests", Harness.host.launchRequests)
            observe(name, "errors", activity.events.filterIsInstance<PaneEvent.Error>().map { it.message })
            observe(name, "automaticRetries", activity.notices.toList())
            assertTrue("the pane left Requested: $states", states.any { it is PaneState.Attached })
            assertTrue("interactive: $final", final is PaneState.Interactive)
            assertTrue(
                "on the first attempt",
                activity.notices.none { it is dev.quantumbagel.autobahn.windows.pane.PaneNotice.Retrying })
        } finally {
            Harness.onMain { activity.specs.clear() }
            runCatching { Harness.await("closed", 5000) { Harness.counts().displays == 0 } }
            Harness.host.stopCompanion()
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 21
    }
}
