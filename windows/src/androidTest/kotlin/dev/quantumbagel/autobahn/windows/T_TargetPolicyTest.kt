// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.windows.Harness.PROBE
import dev.quantumbagel.autobahn.windows.Harness.PROBE_EMBEDDABLE
import dev.quantumbagel.autobahn.windows.Harness.observe
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The companion's target policy, through the real companion: each refused target ends the pane in Failed
 * (REQUEST_FAILED) with a typed refusal, and nothing is made for it (no display, no task). An ordinary app opens.
 */
@RunWith(AndroidJUnit4::class)
class T_TargetPolicyTest {
    private val name = "T_TargetPolicy"

    private fun outcome(target: PaneTarget): Pair<PaneState.Failed, PaneEvent.Error> {
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val before = Harness.counts()
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, target, r) }
            Harness.awaitState({ activity.paneView(PANE) }, "${target.packageName} failed", 15_000) {
                it is PaneState.Failed
            }
            val failed = Harness.onMain { activity.paneView(PANE)!!.paneState } as PaneState.Failed
            val error = activity.events.filterIsInstance<PaneEvent.Error>().first { it.code == Wire.ERR_REFUSED }
            val after = Harness.counts()
            observe(name, "${target.packageName}/${target.className}", "$failed; ${error.refusal}: ${error.message}")
            assertEquals("no display was made", 0, after.displays)
            assertEquals("no task", 0, after.tasksOnDisplays)
            assertEquals(PaneFailure.REQUEST_FAILED, failed.failure)
            assertEquals("counted", before.refusedTargets + 1, after.refusedTargets)
            return failed to error
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    @Test
    fun systemSurfacesAndAutobahnItselfAreRefused() {
        Harness.awaitOn()
        val self = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        for (pkg in listOf(
            "com.android.settings",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.google.android.packageinstaller",
            "com.android.systemui",
            self,
        )) {
            val (_, error) = outcome(PaneTarget(pkg))
            assertEquals(pkg, "DENIED_SURFACE", error.refusal)
        }
    }

    @Test
    fun aClassThatIsNotAnExportedActivityOfThePackageIsRefused() {
        Harness.awaitOn()
        val (_, missing) = outcome(PaneTarget(PROBE, "$PROBE.DoesNotExist"))
        assertEquals("NOT_FOUND", missing.refusal)
        // A real class of the package that is not an activity (the probe's state provider).
        val (_, provider) = outcome(PaneTarget(PROBE, "$PROBE.ProbeStateProvider"))
        assertEquals("NOT_FOUND", provider.refusal)
    }

    @Test
    fun anOrdinaryAppStillOpens() {
        Harness.awaitOn()
        val scenario = Harness.launch()
        val activity = Harness.activity(scenario)
        try {
            val r = Harness.rect(40, 0, Harness.dpToPx(480f), Harness.dpToPx(400f))
            Harness.onMain { activity.specs += PaneSpec(PANE, 1, PaneTarget(PROBE, PROBE_EMBEDDABLE), r) }
            Harness.awaitInteractive({ activity.paneView(PANE) }, "probe", 20_000)
            assertTrue(activity.events.filterIsInstance<PaneEvent.Error>().none { it.code == Wire.ERR_REFUSED })
        } finally {
            Harness.onMain { activity.specs.clear() }
            Harness.await("closed", 8000) { Harness.counts().displays == 0 }
            scenario.close()
        }
    }

    private companion object {
        const val PANE = 51
    }
}
