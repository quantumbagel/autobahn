// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.ComponentName
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.CLOCK
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class F_GenerationAndCyclesTest {
    private val name = "F_GenerationAndCycles"

    /**
     * Generation 1 shows the probe; generation 2 of the same pane shows Clock. The companion's "closed" event for
     * generation 1 arrives after generation 2 took over: it is late, and must be ignored (and counted).
     */
    @Test
    fun t1_lateEventFromAReplacedGenerationIsIgnored() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            val view = { activity.paneView(PANE) }
            Harness.awaitInteractive(view, "generation 1 (probe)")
            val staleBefore = Harness.onMain { Harness.host.staleEventsIgnored }
            Harness.onMain { activity.specs[0] = activity.specs[0].copy(generation = 2, target = PaneTarget(CLOCK)) }
            Harness.awaitInteractive(view, "generation 2 (Clock)", 20_000)
            SystemClock.sleep(1000)
            val staleAfter = Harness.onMain { Harness.host.staleEventsIgnored }
            val gen2 = activity.events.filter { it.paneId == PANE && it.generation == 2 }
            val gen2States = gen2.filterIsInstance<PaneEvent.StateChanged>().map { it.state::class.simpleName }
            observe(name, "staleEventsIgnored before/after", "$staleBefore/$staleAfter")
            observe(name, "generation2States", gen2States)
            observe(
                name,
                "generation2TopPackage",
                Harness.onMain { view()!!.topComponent }?.substringBefore('/')
            )
            assertTrue("the late 'closed' of generation 1 must be ignored", staleAfter > staleBefore)
            assertTrue("generation 2 never closed", gen2States.none { it == "Closed" || it == "Failed" })
            assertEquals(
                CLOCK,
                ComponentName.unflattenFromString(Harness.onMain { view()!!.topComponent }!!)!!.packageName
            )
            assertTrue(
                "no generation-2 event names the probe",
                gen2.filterIsInstance<PaneEvent.TopChanged>().none { it.component?.startsWith(PROBE) == true })
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 5000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    /** 20 rounds of open two panes, resize, swap, close: nothing may be left on the companion's side. */
    @Test
    fun t2_twentyCyclesLeaveNoDisplaysOrTasks() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        val start = Harness.counts()
        observe(name, "countsBefore", start)
        val w = Harness.dpToPx(480f)
        val h = Harness.dpToPx(400f)
        val a = Harness.rect(40, 0, w, h)
        val b = Harness.rect(40 + w + 40, 0, w, h)
        val t0 = SystemClock.uptimeMillis()
        try {
            for (cycle in 1..20) {
                Harness.onMain {
                    activity.specs += PaneSpec(CYCLE_A, cycle, PaneTarget(CLOCK), a)
                    activity.specs += PaneSpec(CYCLE_B, cycle, PaneTarget(PROBE, PROBE_EMBEDDABLE), b)
                }
                Harness.awaitInteractive({ activity.paneView(CYCLE_A) }, "cycle $cycle Clock", 20_000)
                Harness.awaitInteractive({ activity.paneView(CYCLE_B) }, "cycle $cycle probe", 20_000)
                val shorter = Harness.dpToPx(360f)
                Harness.onMain {
                    activity.specs[1] = activity.specs[1].copy(rect = Harness.rect(b.left, 0, w, shorter))
                }
                Harness.await("cycle $cycle resize") { Harness.probeState().getInt("boundsHeightPx") == shorter }
                Harness.onMain {
                    activity.specs[0] = activity.specs[0].copy(rect = Harness.rect(b.left, 0, w, h))
                    activity.specs[1] = activity.specs[1].copy(rect = a)
                }
                Harness.await("cycle $cycle swap") { Harness.probeState().getInt("boundsHeightPx") == h }
                Harness.onMain { activity.specs.clear() }
                Harness.await("cycle $cycle closed", 8000) { Harness.counts().displays == 0 }
                val states = Harness.onMain { activity.events.filter { it.generation == cycle } }
                    .filterIsInstance<PaneEvent.StateChanged>().count { it.state is PaneState.Closed }
                assertEquals("cycle $cycle: both panes closed", 2, states)
            }
            SystemClock.sleep(1500)
            val end = Harness.counts()
            observe(name, "countsAfter20Cycles", end)
            observe(name, "twentyCyclesMs", SystemClock.uptimeMillis() - t0)
            assertEquals("displays", 0, end.displays)
            assertEquals("panes", 0, end.panes)
            assertEquals("tasks on displays", 0, end.tasksOnDisplays)
            assertEquals("tasks launched into panes that still exist", 0, end.launchedTasksAlive)
        } finally {
            Harness.onMain { activity.specs.clear() }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 7
        const val CYCLE_A = 8
        const val CYCLE_B = 9
    }
}
