// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Consecutive open/close launches, each a new generation composed the way the app composes a pane, with no retry by
 * the caller (the app's own 8 s retry does not exist here). Reported per series: how many were interactive on their
 * first attempt (no automatic retry of the library), how many needed its one retry, how many failed and why, and the
 * time from binding to Interactive.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class O_LaunchSeriesTest {
    private val name = "O_LaunchSeries"

    @Test
    fun t1_fortyProbeLaunches() = series("probe", PaneTarget(PROBE, PROBE_EMBEDDABLE), 40)

    @Test
    fun t2_twentyClockLaunches() = series("clock", PaneTarget(CLOCK), 20)

    private class Launch(val n: Int, val interactiveMs: Long?, val retries: Int, val failed: PaneState.Failed?)

    private fun series(label: String, target: PaneTarget, count: Int) {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
        val launches = ArrayList<Launch>()
        try {
            for (n in 1..count) {
                val generation = 100 + n
                val t0 = SystemClock.uptimeMillis()
                Harness.onMain { activity.specs += PaneSpec(PANE, generation, target, r) }
                val view = { activity.paneView(PANE) }
                // Long enough for two full attempts: the library ends every attempt by itself well before this.
                runCatching {
                    Harness.awaitState(view, "$label $n settled", 60_000) {
                        it is PaneState.Interactive || it is PaneState.Failed
                    }
                }
                val ofThis =
                    activity.timedEvents.filter { it.second.paneId == PANE && it.second.generation == generation }
                val interactiveAt = ofThis.firstOrNull {
                    (it.second as? PaneEvent.StateChanged)?.state is PaneState.Interactive
                }?.first
                val retries = activity.notices.count { it is PaneNotice.Retrying && it.generation == generation }
                val failed = Harness.onMain { view()?.paneState } as? PaneState.Failed
                launches += Launch(n, interactiveAt?.let { it - t0 }, retries, failed)
                if (retries > 0 || failed != null) {
                    observe(
                        name,
                        "$label $n",
                        "retries $retries ${activity.notices.filter { it.generation == generation }} final $failed"
                    )
                }
                Harness.onMain { activity.specs.clear() }
                Harness.await("$label $n closed", 8000) { Harness.counts().displays == 0 }
            }
        } finally {
            Harness.onMain { activity.specs.clear() }
            scenario.close()
        }
        val times = launches.mapNotNull { it.interactiveMs }.sorted()
        val first = launches.count { it.interactiveMs != null && it.retries == 0 }
        val afterRetry = launches.count { it.interactiveMs != null && it.retries > 0 }
        val failed = launches.filter { it.failed != null }
        val median =
            if (times.isEmpty()) -1 else if (times.size % 2 == 1) times[times.size / 2] else (times[times.size / 2 - 1] + times[times.size / 2]) / 2
        observe(
            name,
            "$label summary",
            "launches $count, interactive on the first attempt $first, after the one automatic retry $afterRetry, failed ${failed.size} ${failed.map { "#${it.n} ${it.failed!!.failure}: ${it.failed.reason}" }}"
        )
        observe(
            name,
            "$label msBindToInteractive",
            "median $median, min ${times.firstOrNull()}, p90 ${times.getOrNull((times.size * 9) / 10 - 1)}, max ${times.lastOrNull()}, all $times"
        )
        observe(name, "$label countsAfter", Harness.counts())
        assertEquals("$label: every launch interactive (failed: ${failed.map { it.n }})", count, first + afterRetry)
    }

    private companion object {
        const val PANE = 40
    }
}
