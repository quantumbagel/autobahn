// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.AppPaneView
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Security review M2, the pane side: holds the probe in a pane while another app (`:car`'s test APK,
 * `ForeignDisplayAccessTest`, a uid of its own) tries to see, launch onto or draw on the pane's display, and records
 * what showed up on the display meanwhile. Observation only; run by hand with `-e foreignHoldMillis N` (skipped
 * otherwise). Prints `READY <displayId>` when the pane is interactive.
 */
@RunWith(AndroidJUnit4::class)
class U_ForeignAppAccessTest {
    private val name = "U_ForeignAppAccess"

    @Test
    fun holdAPaneWhileAnotherAppTriesItsDisplay() {
        val hold = InstrumentationRegistry.getArguments().getString("foreignHoldMillis")?.toLongOrNull()
        assumeTrue("run with -e foreignHoldMillis N", hold != null)
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val view: () -> AppPaneView? = { activity.paneView(PANE) }
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            Harness.awaitInteractive(view, "probe", 20_000)
            val displayId = Harness.onMain { view()!!.displayId }
            observe(name, "flags", Harness.host.liveCounts())
            observe(name, "READY", displayId)
            val tops = LinkedHashSet<String?>()
            val until = SystemClock.uptimeMillis() + hold!!
            while (SystemClock.uptimeMillis() < until) {
                tops += Harness.onMain { view()!!.topComponent }
                SystemClock.sleep(100)
            }
            observe(name, "topsSeenOnThePaneDisplay", tops)
            observe(name, "appLeft", activity.events.filterIsInstance<PaneEvent.AppLeft>())
            observe(name, "paneStateAtEnd", Harness.onMain { view()!!.paneState })
            observe(name, "countsAtEnd", Harness.counts())
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 61
    }
}
