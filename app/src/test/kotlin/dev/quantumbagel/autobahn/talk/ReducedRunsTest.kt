// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditOutcome
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.importer.InstalledApps
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.home.AppCapabilityCheck
import dev.quantumbagel.autobahn.home.FakeMessages
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.vehicle.automation.ActionContext
import dev.quantumbagel.autobahn.vehicle.automation.ActionPosition
import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.Outcome
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RunKey
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shortcut placeholders resolve at once, no automation places one, and a run in a reduced form says so. */
class ReducedRunsTest {
    private val music = "com.example.music"

    @Test
    fun aShortcutPaneIsResolvedAtOnceNothingWaitsFifteenSeconds() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        val r = editor.submit(
            EditRequest(
                "add",
                EditSource.VOICE,
                editor.live.revision,
                EditOp.AddPane(PaneContent.App(music, HostingMode.SHORTCUT, "Music"))
            ),
        ) as EditResult.Committed
        val start = currentTime
        val outcome = TileOutcomeWatcher().await(editor, r.requestId, r.affectedPanes)
        assertTrue("$outcome", outcome is EditOutcome.AllAppeared)
        assertEquals("no virtual time passed", start, currentTime)
        assertTrue(OutcomeReports.drawnHere(PaneContent.App(music, HostingMode.SHORTCUT)))
        assertTrue(!OutcomeReports.drawnHere(PaneContent.App(music, HostingMode.EMBEDDED)))
    }

    @Test
    fun withAppWindowsOffAnOpenAppActionFailsSaysWhyAndLeavesTheLayoutAsItWas() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        val capability = AppCapabilityCheck(InstalledApps { it == music }, FakeMessages) { false }
        val executor = LiveHostingExecutor(
            ScreenEditorActionExecutor {
                DashboardHost(
                    editor,
                    f.registry,
                    { f.state.profile },
                    outcomes = TileOutcomeWatcher()
                )
            },
            capability,
        )
        val before = editor.live
        val open = ActionSpec(
            ScreenEditorActionExecutor.OPEN_APP,
            mapOf("package" to music, "label" to "Music", "mode" to "embedded")
        )
        val key = RunKey("open-music", "s1", 1)
        val first =
            executor.execute(open, ActionContext(key, "s1", DrivingDecision.OffTrip, 0), ActionPosition(key, 0, 1))
        runCurrent()
        assertEquals(ActionResult.Failed("Music needs App windows"), first)
        assertEquals(before, editor.live)

        // Already on screen as a shortcut the person placed: still not the app running, and it stays as it is.
        editor.submit(
            EditRequest(
                "add",
                EditSource.TOUCH,
                editor.live.revision,
                EditOp.AddPane(PaneContent.App(music, HostingMode.SHORTCUT, "Music"))
            ),
        ) as EditResult.Committed
        val placed = editor.live
        val again = RunKey("open-music", "s2", 1)
        val second =
            executor.execute(open, ActionContext(again, "s2", DrivingDecision.OffTrip, 0), ActionPosition(again, 0, 1))
        assertEquals(ActionResult.Failed("Music needs App windows"), second)
        assertEquals(placed, editor.live)
    }

    @Test
    fun theAutomationsPageShowsARunCarriedOutInAReducedFormWithItsDetail() = runBlocking {
        val clock = ManualClock(0)
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
        val executor = RecordingActionExecutor { ActionResult.Partial("Music was placed as a shortcut") }
        val engine = AutomationEngine(SignalRegistry.standard(), monitor, InMemoryRunLedger(), executor, clock)
        val rule = AutomationRule(
            "on-park", "Music when I park", Trigger.BecameParked(),
            actions = listOf(ActionSpec("open_app", mapOf("package" to music))), limits = Limits(cooldownMs = 1_000),
        )
        engine.propose(rule)
        engine.approve(rule.id, rule.fingerprint)
        val car = SignalSource.headUnit()
        monitor.onLink(LinkEvent.LinkUp("trip"))
        fun sample(kmh: Double, gear: GearPosition) {
            monitor.onSample(
                SignalSample(
                    Signals.SPEED,
                    SignalValue.Numeric(kmh, SignalUnit.KM_PER_H),
                    car,
                    clock.nowMs()
                )
            )
            monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(gear), car, clock.nowMs()))
        }
        repeat(6) { clock.advance(250); sample(30.0, GearPosition.DRIVE); engine.tick() }
        repeat(10) { clock.advance(250); sample(0.0, GearPosition.PARK); engine.tick() }
        assertEquals(1, executor.calls.size)

        val row = AutomationsModel(engine, SignalRegistry.standard(), SyntheticDrives.ALL).snapshot().rules.single()
        assertEquals(Outcome.RAN_REDUCED, row.outcome)
        assertTrue("${row.reducedDetail}", row.reducedDetail!!.contains("Music was placed as a shortcut"))
    }
}
