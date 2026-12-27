// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.bridge.VehicleBridge
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.dashboard.OutcomeWatcher
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.ScreenEditor
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.pane.PaneObservation
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4: an `open_app` automation never blocks the ticker on an outcome wait. With App windows off the pane is a shortcut,
 * Autobahn's own drawing, decided at once; with it on, an app pane that has not appeared yet is reported as requested
 * and the editor still records what really happened later.
 */
class OpenAppOutcomeTest {
    private class Rig(scope: TestScope, reportApps: Boolean, failApps: Boolean = false) {
        private val clock = Clock { scope.testScheduler.currentTime }
        private val vclock = VehicleClock { scope.testScheduler.currentTime }
        private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), vclock), vclock)
        private val tiles = TileRegistry.builtIn()
        val editor = ScreenEditor(
            InMemoryScreenStore(Screens.row(listOf("tile:clock")), clock), tiles, clock, { DisplayProfiles.WIDE_CAR },
            VehicleBridge.parkGate { monitor },
            // This test's own "every content can be shown"; the editor's default refuses apps.
            CapabilityCheck { CapabilityVerdict.Supported },
        )

        /** Like the app's watcher: tiles reported at once, embedded app panes only by their host, then `:core` waits. */
        private val watcher = OutcomeWatcher { editor, id, panes ->
            for (p in panes) {
                when (val c = editor.live.layout.content(p)) {
                    is PaneContent.Tile, PaneContent.Empty -> editor.report(id, p, PaneObservation.Appeared)
                    is PaneContent.App -> if (c.mode == HostingMode.EMBEDDED && reportApps) {
                        editor.report(
                            id,
                            p,
                            if (failApps) PaneObservation.Failed("the app did not start") else PaneObservation.Appeared
                        )
                    }

                    else -> Unit
                }
            }
            editor.awaitOutcome(id)
        }
        val executor = ScreenEditorActionExecutor {
            DashboardHost(
                editor,
                tiles,
                { DisplayProfiles.WIDE_CAR },
                outcomes = watcher
            )
        }
        val context = ActionContext(RunKey("on-park", "car-1", 1), "car-1", monitor.recheck().decision, 0)
    }

    private fun open(mode: String) = ActionSpec(
        ScreenEditorActionExecutor.OPEN_APP,
        mapOf("package" to "org.example.music", "label" to "Example Music", "mode" to mode),
        Allowance.VERIFIED_PARK_ONLY,
    )

    @Test
    fun appWindowsOffAShortcutPaneIsDecidedAtOnceAndNeverRecordedAsFailed() = runTest {
        val rig = Rig(this, reportApps = false)
        val start = testScheduler.currentTime
        val r = rig.executor.execute(open("shortcut"), rig.context)
        assertEquals("no outcome wait on the ticker", start, testScheduler.currentTime)
        assertTrue("a shortcut is a reduced form of opening the app: $r", r is ActionResult.Partial)
        val detail = (r as ActionResult.Partial).detail
        assertTrue(detail, detail.contains("placed as a shortcut"))
        assertTrue(detail, detail.contains("App windows is off"))
        testScheduler.advanceTimeBy(20_000)
        testScheduler.runCurrent()
        val outcome = rig.editor.outcome("auto:on-park/car-1#1:open_app")
        assertTrue(
            "the shortcut pane counts as appeared, not failed after 15 s: $outcome",
            outcome is EditOutcome.AllAppeared
        )
    }

    @Test
    fun appWindowsOnAPaneThatHasNotAppearedYetDoesNotBlockAndIsStillRecordedLater() = runTest {
        val rig = Rig(this, reportApps = false)
        val start = testScheduler.currentTime
        val r = rig.executor.execute(open("embedded"), rig.context)
        assertEquals("no outcome wait on the ticker", start, testScheduler.currentTime)
        assertTrue("a requested, unobserved pane is a reduced result: $r", r is ActionResult.Partial)
        val detail = (r as ActionResult.Partial).detail
        assertTrue(detail, detail.contains("hasn't appeared yet"))
        testScheduler.advanceTimeBy(16_000)
        testScheduler.runCurrent()
        assertTrue(
            "the detached wait still lets the editor record what happened",
            rig.editor.outcome("auto:on-park/car-1#1:open_app") is EditOutcome.PaneFailed,
        )
    }

    @Test
    fun appWindowsOnAnOutcomeKnownAtOnceIsUsedAtOnce() = runTest {
        val appeared = Rig(this, reportApps = true)
        assertEquals(ActionResult.Done::class, appeared.executor.execute(open("embedded"), appeared.context)::class)
        val failed = Rig(this, reportApps = true, failApps = true)
        val r = failed.executor.execute(open("embedded"), failed.context)
        assertTrue(r.toString(), r is ActionResult.Failed && r.reason.contains("didn't appear"))
    }

    @Test
    fun alreadyOnScreenSaysWhatIsThere() = runTest {
        val rig = Rig(this, reportApps = false)
        rig.executor.execute(open("shortcut"), rig.context)
        val again = rig.executor.execute(open("embedded"), rig.context.copy(runKey = RunKey("on-park", "car-1", 2)))
        assertEquals(ActionResult.Done("Example Music is already on your layout as a shortcut."), again)
    }
}
