// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * The pane's host activity is recreated (`ActivityScenario.recreate()`, as Android does on a configuration change the
 * activity does not handle): the pane is suspended, not closed, and the new activity's pane takes it back.
 *
 * - t1: probe pane Interactive, tapped; after the recreation the same task id, the same probe process, the same tap
 *   count in the probe, the same display, and the pane Interactive again ([PaneNotice.Reattached]).
 * - t2: the new activity never shows the pane again: it is closed after `paneDeadlines.reattachMillis`, nothing left.
 *
 * Probe app only; nothing else is stopped or changed. No arguments.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Y_RecreationKeepsAppTest {
    private val name = "Y_RecreationKeepsApp"
    private val paneId = 93

    private fun probePid(): String = Harness.shell("pidof $PROBE").trim()

    /** The task id of the probe's embeddable task (its own affinity), from `dumpsys activity activities`. */
    private fun probeTask(): Int? = Regex("#(\\d+)[^\\n]*dev\\.quantumbagel\\.autobahn\\.probe\\.embeddable")
        .find(Harness.shell("dumpsys activity activities"))?.groupValues?.get(1)?.toIntOrNull()

    private fun openProbe(activity: PaneTestActivity) {
        Harness.onMain {
            activity.specs += PaneSpec(paneId, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), Harness.rect(40, 40, 800, 600))
        }
        Harness.awaitInteractive({ activity.paneView(paneId) }, "probe", 45_000)
    }

    @Test
    fun t1_recreationKeepsTheSameTaskProcessAndState() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        try {
            val first = Harness.activity(scenario)
            openProbe(first)
            val view = Harness.onMain { first.paneView(paneId)!! }
            Harness.await("the probe reports its tap region") { Harness.probeState().getInt("tapCenterY") > 0 }
            val s = Harness.probeState()
            val start = s.getInt("count")
            repeat(3) {
                Harness.tapDisplayPoint(view, s.getInt("tapCenterX").toFloat(), s.getInt("tapCenterY").toFloat())
                SystemClock.sleep(250)
            }
            Harness.await("3 taps counted") { Harness.probeState().getInt("count") >= start + 3 }
            val count = Harness.probeState().getInt("count")
            val pid = probePid()
            val task = probeTask()
            val display = Harness.onMain { view.displayId }
            val reattachedBefore = Harness.onMain { Harness.host.reattached }
            observe(name, "t1 before", "count $count pid $pid task $task display $display")
            assertTrue("the probe runs", pid.isNotBlank())

            scenario.recreate()
            val second = Harness.activity(scenario)
            assertTrue("a new activity", second !== first)
            // The new activity composes its panes again (as Home does from its state).
            openProbe(second)
            val after = Harness.onMain { second.paneView(paneId)!! }
            val countAfter = Harness.probeState().getInt("count")
            observe(
                name,
                "t1 after",
                "count $countAfter pid ${probePid()} task ${probeTask()} display ${Harness.onMain { after.displayId }} notices ${second.notices}"
            )
            assertEquals("the same probe process", pid, probePid())
            assertEquals("the same task", task, probeTask())
            assertEquals("the same count in the probe (its state was kept)", count, countAfter)
            assertEquals("the same display", display, Harness.onMain { after.displayId })
            assertEquals("taken back once", reattachedBefore + 1, Harness.onMain { Harness.host.reattached })
            assertNotNull(second.notices.firstOrNull { it is PaneNotice.Reattached })
            // And it still takes taps.
            val s2 = Harness.probeState()
            Harness.tapDisplayPoint(after, s2.getInt("tapCenterX").toFloat(), s2.getInt("tapCenterY").toFloat())
            Harness.await("a tap after the recreation") { Harness.probeState().getInt("count") >= countAfter + 1 }
        } finally {
            Harness.onMain { Harness.activity(scenario).specs.clear() }
            Harness.await("closed", 8_000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    @Test
    fun t2_aPaneNobodyTakesBackIsClosedAfterTheGrace() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        try {
            openProbe(Harness.activity(scenario))
            val expiredBefore = Harness.onMain { Harness.host.reattachExpired }
            val grace = Harness.onMain { Harness.host.paneDeadlines.reattachMillis }
            scenario.recreate() // the new activity does not show the pane
            assertEquals("kept during the grace", 1, Harness.counts().displays)
            Harness.await("closed after the grace", grace + 8_000) { Harness.counts().displays == 0 }
            Harness.await("no task left", 5_000) { Harness.counts().tasksOnDisplays == 0 }
            assertEquals(expiredBefore + 1, Harness.onMain { Harness.host.reattachExpired })
            observe(name, "t2", "closed after ${grace} ms grace; counts ${Harness.counts()}")
        } finally {
            scenario.close()
        }
    }
}
