// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneDeadlines
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A stage whose deadline passes: the pane retries once by itself, says why, then ends in Failed with the stage's type,
 * and leaves nothing behind on the companion. The deadline is made impossible to meet (1 ms to attach) instead of
 * breaking the companion.
 */
@RunWith(AndroidJUnit4::class)
class P_DeadlineTest {
    private val name = "P_Deadline"

    @Test
    fun aMissedDeadlineRetriesOnceThenFailsWithItsTypeAndReleasesEverything() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val saved = Harness.onMain { Harness.host.paneDeadlines }
        try {
            Harness.onMain { Harness.host.paneDeadlines = PaneDeadlines(attachMillis = 1) }
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            Harness.awaitState({ activity.paneView(PANE) }, "failed", 15_000) { it is PaneState.Failed }
            val failed = Harness.onMain { activity.paneView(PANE)!!.paneState } as PaneState.Failed
            val retries = activity.notices.filterIsInstance<PaneNotice.Retrying>()
            val states = activity.events.filterIsInstance<PaneEvent.StateChanged>().map { it.state::class.simpleName }
            Harness.await("nothing left on the companion", 8000) { Harness.counts().displays == 0 }
            observe(name, "states", states)
            observe(name, "retries", retries)
            observe(name, "failed", failed)
            observe(name, "countsAfter", Harness.counts())
            assertEquals("exactly one automatic retry", 1, retries.size)
            assertEquals(PaneFailure.NOT_ATTACHED, retries.single().failure)
            assertEquals(PaneFailure.NOT_ATTACHED, failed.failure)
            assertEquals("the companion did not make the pane's display within 1 ms", failed.reason)
            assertEquals(
                "two requests: the first attempt and the retry",
                listOf("Requested", "Requested", "Failed"),
                states.filter { it != "Attached" })
        } finally {
            Harness.onMain { Harness.host.paneDeadlines = saved }
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 50
    }
}
