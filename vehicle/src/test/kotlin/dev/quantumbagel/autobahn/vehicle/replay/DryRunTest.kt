// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.HoldReason
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DryRunTest {
    private val registry = SignalRegistry.standard()

    @Test
    fun aDryRunOfTheAcceptanceReplayReportsWhatWouldHaveFiredAndWhyAndExecutesNothing() = runTest {
        // A live engine with a real (recording) executor and ledger, and the proposal not yet approved.
        val rig = Rig()
        val executor = RecordingActionExecutor()
        val ledger = InMemoryRunLedger()
        val engine = AutomationEngine(rig.registry, rig.monitor, ledger, executor, rig.clock)
        engine.propose(parkRule())

        val report = DryRun.run(engine.rule("on-park")!!, fixture("acceptance-drive-light-gap-park"), registry)

        assertEquals(1, report.wouldRunCount)
        assertEquals(0, report.heldBackCount)
        val entry = report.entries.single()
        assertEquals(26_000L, entry.atMs)
        assertTrue(entry.wouldRun)
        assertEquals("when you parked", entry.why)
        assertTrue(entry.detail, entry.detail.contains("Would open_app (app=example, pane=right)."))
        assertEquals("on-park", report.ruleId)
        assertEquals(
            "Tried on acceptance: drive, stop at a light, sensor gap, verified Park, repeated Park samples. " +
                    "It would run once and skip 0 times. Nothing ran.",
            report.text().lines().first(),
        )
        assertTrue(report.text(), report.text().contains("\nAt 0:26, it would run when you parked."))

        assertEquals("the live executor was never called", 0, executor.calls.size)
        assertEquals("the live ledger was never written", emptyList<Any>(), ledger.records())
        assertFalse("the proposal stays unapproved", engine.rule("on-park")!!.isApproved)
    }

    @Test
    fun aDryRunSaysWhatItWouldHaveHeldBackAndWhy() = runTest {
        val report = DryRun.run(parkRule(cooldownMs = 60_000), fixture("park-drive-park"), registry)
        assertEquals(1, report.wouldRunCount)
        assertEquals(1, report.heldBackCount)
        val held = report.entries.single { !it.wouldRun }
        assertEquals(HoldReason.COOLDOWN, held.holdReason)
        assertEquals(20_000L, held.atMs)
        assertTrue(report.text(), report.text().contains("\nAt 0:20, skipped. It ran too recently."))
    }

    @Test
    fun aDryRunAppliesTheConditionsToTheTimeline() = runTest {
        val rule = parkRule(conditions = listOf(Condition.Expr("fuel_level > 20 %")))
        val report = DryRun.run(rule, fixture("acceptance-drive-light-gap-park"), registry)
        assertEquals(0, report.wouldRunCount)
        val held = report.entries.single()
        assertEquals(HoldReason.CONDITION_UNKNOWN, held.holdReason)
        assertTrue(held.detail.contains("no fuel level data yet"))
    }

    @Test
    fun aDryRunOfATimelineWhereNothingHappensReportsNothing() = runTest {
        val report = DryRun.run(parkRule(), fixture("connect-while-parked"), registry)
        assertEquals(emptyList<DryRunEntry>(), report.entries)
        assertTrue(report.text(), report.text().contains("It would run 0 times and skip 0 times."))
    }

    @Test
    fun aDryRunTreatsAPausedUnapprovedRuleAsApprovedAndRunning() = runTest {
        val rule = parkRule().copy(paused = true)
        assertFalse(rule.isApproved)
        assertEquals(1, DryRun.run(rule, fixture("acceptance-drive-light-gap-park"), registry).wouldRunCount)
    }

    @Test
    fun aDryRunIsRepeatable() = runTest {
        val a = DryRun.run(parkRule(), fixture("park-drive-park"), registry)
        val b = DryRun.run(parkRule(), fixture("park-drive-park"), registry)
        assertEquals(a, b)
    }
}
