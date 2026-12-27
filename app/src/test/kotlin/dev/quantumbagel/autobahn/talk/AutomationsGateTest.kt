// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.vehicle.automation.ActionResult
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.ApprovalState
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.capabilityAnswer
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Automations page's approve, pause, resume and delete, with the same check the app's host passes the model: driving
 * holds none of them back, and only the definition the person reviewed is approved.
 */
class AutomationsGateTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
    private val engine = AutomationEngine(
        SignalRegistry.standard(), monitor, InMemoryRunLedger(),
        RecordingActionExecutor { ActionResult.Done() }, clock,
    )
    private val model = AutomationsModel(engine, SignalRegistry.standard(), SyntheticDrives.ALL) {
        monitor.capabilityAnswer(Capability.AUTOMATION_EDITING).takeIf { it.restricted }?.message
    }
    private val rule = AutomationRule(
        "on-park", "Music when I park", Trigger.BecameParked(),
        actions = listOf(ActionSpec("open_app", mapOf("package" to "com.example.music"))),
    )

    private fun drive() {
        monitor.onLink(LinkEvent.LinkUp("trip"))
        monitor.onSample(
            SignalSample(
                Signals.SPEED,
                SignalValue.Numeric(40.0, SignalUnit.KM_PER_H),
                SignalSource.headUnit(),
                clock.nowMs()
            ),
        )
    }

    @Test
    fun whileTheCarMovesTheChangesGoThroughAndOnlyTheReviewedRuleIsApproved() {
        engine.propose(rule)
        drive()
        assertTrue(monitor.recheck().decision.restricted)
        val stale = model.approve(rule.id, "stale review")
        assertTrue("$stale", stale is PageChange.Refused)
        assertEquals(ApprovalState.UNAPPROVED, engine.preview(rule.id)!!.state)
        assertEquals(PageChange.Done, model.approve(rule.id, rule.fingerprint))
        assertEquals(ApprovalState.APPROVED, engine.preview(rule.id)!!.state)
        assertEquals(PageChange.Done, model.pause(rule.id))
        assertEquals(PageChange.Done, model.resume(rule.id))
        assertEquals(PageChange.Done, model.delete(rule.id))
        assertNull(engine.rule(rule.id))
    }

    @Test
    fun onlyInParkCanBeTakenOutOfAnApprovedRuleAndThenNeedsApprovalAgain() = runTest {
        engine.propose(rule)
        model.approve(rule.id, rule.fingerprint)
        assertTrue("approved with it", engine.preview(rule.id)!!.parkOnly)
        var ui = model.onIntent(AutomationIntent.Edit(rule.id), AutomationsUi())
        val draft = ui.editor!!.draft
        val anywhere = draft.copy(actions = draft.actions.map { it.copy(allowance = Allowance.ANY_STATE) })
        ui = model.onIntent(AutomationIntent.ChangeDraft(anywhere), ui)
        val preview = ui.editor!!.preview!!
        assertTrue("${preview.actions}", !preview.parkOnly && preview.actions.none { "Park" in it })
        assertTrue("nothing changed yet", engine.rule(rule.id)!!.isApproved)

        ui = model.onIntent(AutomationIntent.SaveDraft(preview.fingerprint, turnOn = false), ui)
        assertNull(ui.message, ui.editor)
        assertEquals(ApprovalState.UNAPPROVED, engine.preview(rule.id)!!.state)
        assertTrue("the old review does not approve it", model.approve(rule.id, rule.fingerprint) is PageChange.Refused)
        assertEquals(PageChange.Done, model.approve(rule.id, preview.fingerprint))
        assertEquals(ApprovalState.APPROVED, engine.preview(rule.id)!!.state)
    }

    @Test
    fun offTripTheChangesGoThroughAsBefore() {
        engine.propose(rule)
        assertEquals(PageChange.Done, model.approve(rule.id, rule.fingerprint))
        assertEquals(ApprovalState.APPROVED, engine.preview(rule.id)!!.state)
        assertEquals(PageChange.Done, model.pause(rule.id))
        assertEquals(PageChange.Done, model.delete(rule.id))
        assertNull(engine.rule(rule.id))
    }
}
