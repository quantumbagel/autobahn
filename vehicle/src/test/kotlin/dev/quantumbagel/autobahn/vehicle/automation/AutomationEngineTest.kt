// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Approval, edit, pause, delete, limits, conditions and the last-moment checks. */
class AutomationEngineTest {

    private fun parkDrivePark() = ReplaySession(fixture("park-drive-park"))

    // ------------------------------------------------------------------ approval

    @Test
    fun aProposedRuleDoesNothingUntilItIsApproved() = runTest {
        val s = parkDrivePark()
        assertTrue(s.engine.propose(parkRule(cooldownMs = 5_000)) is RuleChange.Changed)
        s.runTo("first-park-settled")
        assertEquals("driving and parking happened, but nobody approved the rule", 0, s.recorder.calls.size)
        s.explain("on-park").also {
            it.assertHas<Reason.Unapproved>()
            assertEquals(1, it.reasons.size)
            assertEquals(Outcome.NEVER_FIRED, it.outcome)
        }
        assertEquals(emptyList<RunRecord>(), s.ledger.records())
    }

    @Test
    fun approvalStartsWatchingFromThenOnNotRetroactively() = runTest {
        val s = parkDrivePark()
        s.engine.propose(parkRule(cooldownMs = 5_000))
        s.runTo("drove")
        // Driving was already seen, but while the rule was unapproved: the approval itself does not fire anything.
        assertTrue(s.engine.approve("on-park", s.engine.preview("on-park")!!.fingerprint) is RuleChange.Changed)
        assertEquals(0, s.recorder.calls.size)
        s.runTo("first-park-settled")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun aProposalCarryingItsOwnApprovalIsStillUnapproved() {
        val s = parkDrivePark()
        val result = s.engine.propose(parkRule().approvedAs("someone", 1)) as RuleChange.Changed
        assertFalse(result.rule.isApproved)
        assertNull(result.rule.approval)
    }

    @Test
    fun approvalIsForTheDefinitionThePersonReviewed() {
        val s = parkDrivePark()
        s.engine.propose(parkRule())
        val reviewed = s.engine.preview("on-park")!!.fingerprint
        s.engine.edit("on-park", RuleEdit(limits = Limits(1_000)))
        val stale = s.engine.approve("on-park", reviewed)
        assertTrue(stale is RuleChange.StaleReview)
        assertFalse(s.engine.rule("on-park")!!.isApproved)
        assertEquals(s.engine.preview("on-park")!!.fingerprint, (stale as RuleChange.StaleReview).current.fingerprint)
        assertTrue(
            s.engine.approve(
                "on-park",
                s.engine.preview("on-park")!!.fingerprint,
                approvedBy = "driver"
            ) is RuleChange.Changed
        )
        assertEquals("driver", s.engine.rule("on-park")!!.approval!!.approvedBy)
    }

    @Test
    fun anInvalidProposalAndADuplicateIdAreRefused() {
        val s = parkDrivePark()
        assertTrue(s.engine.propose(parkRule().copy(actions = emptyList())) is RuleChange.Invalid)
        assertTrue(s.engine.propose(parkRule()) is RuleChange.Changed)
        assertEquals(RuleChange.DuplicateId("on-park"), s.engine.propose(parkRule()))
        assertEquals(RuleChange.NotFound("nope"), s.engine.approve("nope", "x"))
    }

    @Test
    fun anInvalidRuleCannotBeApproved() {
        val s = ReplaySession(timeline("0 link up s1"), rules = listOf(parkRule().copy(actions = emptyList())))
        assertTrue(s.engine.approve("on-park", s.engine.rule("on-park")!!.fingerprint) is RuleChange.Invalid)
    }

    // ------------------------------------------------------------------ edit

    @Test
    fun editingTheTriggerConditionsActionsOrLimitsReturnsTheRuleToUnapproved() {
        val s = parkDrivePark()
        val edits = mapOf(
            "trigger" to RuleEdit(trigger = Trigger.BecameParked(2_000)),
            "conditions" to RuleEdit(conditions = listOf(Condition.Expr("night"))),
            "actions" to RuleEdit(actions = listOf(ActionSpec("go_home"))),
            "limits" to RuleEdit(limits = Limits(5_000, true)),
        )
        edits.forEach { (name, edit) ->
            s.engine.delete("on-park")
            s.install(parkRule())
            val before = s.engine.rule("on-park")!!
            assertTrue(name, before.isActive)
            val after = (s.engine.edit("on-park", edit) as RuleChange.Changed).rule
            assertFalse("$name edit must un-approve", after.isApproved)
            assertNull(name, after.approval)
            assertEquals(name, before.revision + 1, after.revision)
            assertEquals(s.engine.rule("on-park"), after)
        }
    }

    @Test
    fun renamingOrAnEditThatChangesNothingKeepsTheApproval() {
        val s = parkDrivePark()
        s.install(parkRule())
        val renamed = (s.engine.edit("on-park", RuleEdit(name = "Better name")) as RuleChange.Changed).rule
        assertTrue(renamed.isApproved)
        assertEquals("Better name", renamed.name)
        val same =
            (s.engine.edit("on-park", RuleEdit(trigger = Trigger.BecameParked(1_000))) as RuleChange.Changed).rule
        assertTrue(same.isApproved)
        assertEquals(1, same.revision)
    }

    @Test
    fun anInvalidEditChangesNothing() {
        val s = parkDrivePark()
        s.install(parkRule())
        val bad = s.engine.edit("on-park", RuleEdit(conditions = listOf(Condition.Expr("fuel >"))))
        assertTrue(bad is RuleChange.Invalid)
        assertTrue(s.engine.rule("on-park")!!.isActive)
        assertEquals(RuleChange.NotFound("zzz"), s.engine.edit("zzz", RuleEdit(name = "x")))
    }

    @Test
    fun aRuleEditedAfterApprovalStopsFiringUntilApprovedAgain() = runTest {
        val s = parkDrivePark()
        s.install(parkRule(cooldownMs = 5_000))
        s.runTo("drove")
        s.engine.edit("on-park", RuleEdit(limits = Limits(4_000)))
        s.runTo("first-park-settled")
        assertEquals(0, s.recorder.calls.size)
        s.explain("on-park").assertHas<Reason.Unapproved>()
    }

    // ------------------------------------------------------------------ pause / resume / delete

    @Test
    fun aPausedRuleDoesNotFireAndResumesDisarmed() = runTest {
        val s = parkDrivePark()
        s.install(parkRule(cooldownMs = 5_000))
        s.runTo("drove")
        s.engine.pause("on-park")
        s.runTo("first-park-settled")
        assertEquals(0, s.recorder.calls.size)
        s.explain("on-park").also {
            it.assertHas<Reason.Paused>()
            assertEquals(1, it.reasons.size)
        }
        // Resumed while parked: it has not seen driving since, so the parked car is not an event.
        s.engine.resume("on-park")
        s.runTo("drove-again")
        assertEquals(0, s.recorder.calls.size)
        s.runTo("second-park")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun deletingARuleRemovesItAndItsExplanation() = runTest {
        val s = parkDrivePark()
        s.install(parkRule())
        assertTrue(s.engine.delete("on-park") is RuleChange.Changed)
        assertNull(s.engine.rule("on-park"))
        assertNull(s.engine.explain("on-park"))
        assertNull(s.engine.preview("on-park"))
        assertEquals(RuleChange.NotFound("on-park"), s.engine.delete("on-park"))
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
    }

    @Test
    fun aRulePausedDeletedOrEditedBetweenTheEdgeAndTheRunDoesNotRun() = runTest {
        suspend fun held(change: (ReplaySession) -> Unit): RunRecord {
            val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false)
            s.install(parkRule())
            s.runTo("edge")
            change(s)
            val record = (s.executePending().single() as RunOutcome.Finished).record
            assertEquals(0, s.recorder.calls.size)
            return record
        }
        listOf<(ReplaySession) -> Unit>(
            { it.engine.pause("on-park") },
            { it.engine.delete("on-park") },
            { it.engine.edit("on-park", RuleEdit(actions = listOf(ActionSpec("go_home")))) },
        ).forEach { change ->
            val record = held(change)
            assertEquals(RunStatus.HELD_BACK, record.status)
            assertEquals(HoldReason.RULE_CHANGED, record.holdReason)
        }
    }

    @Test
    fun theHostIsToldWhenTheRulesChangeSoItCanSaveThem() {
        val saved = ArrayList<List<AutomationRule>>()
        val rig = dev.quantumbagel.autobahn.vehicle.Rig()
        val engine = AutomationEngine(
            rig.registry,
            rig.monitor,
            InMemoryRunLedger(),
            RecordingActionExecutor(),
            rig.clock,
            onRulesChanged = { saved += it })
        engine.propose(parkRule())
        engine.approve("on-park", engine.rule("on-park")!!.fingerprint)
        engine.pause("on-park")
        assertEquals(3, saved.size)
        val restored = (RuleBookJson.decode(RuleBookJson.encode(saved.last())) as Decoded.Ok).value
        assertEquals(engine.rules(), restored)
        assertTrue(restored.single().paused)
    }

    // ------------------------------------------------------------------ limits

    @Test
    fun cooldownHoldsASecondRunBackAndSaysUntilWhen() = runTest {
        val s = parkDrivePark()
        s.install(parkRule(cooldownMs = 60_000))
        s.runToEnd()
        assertEquals("the second parking is 10 s after the first", 1, s.recorder.calls.size)
        val records = s.ledger.records()
        assertEquals(listOf(RunStatus.EXECUTED, RunStatus.HELD_BACK), records.map { it.status })
        assertEquals(HoldReason.COOLDOWN, records[1].holdReason)
        assertEquals("It ran too recently. It can run again in 50 s.", records[1].detail)
        s.explain("on-park").also {
            assertEquals(Outcome.HELD_BACK, it.outcome)
            assertEquals(Reason.CooldownActive(70_000), it.reasons.filterIsInstance<Reason.CooldownActive>().single())
        }
    }

    @Test
    fun aRunIsAllowedOnceTheCooldownHasPassed() = runTest {
        val s = parkDrivePark()
        s.install(parkRule(cooldownMs = 9_000))
        s.runToEnd()
        assertEquals(2, s.recorder.calls.size)
        // The second run started a fresh 9 s cooldown of its own.
        assertEquals(
            Reason.CooldownActive(29_000),
            s.explain("on-park").reasons.filterIsInstance<Reason.CooldownActive>().single()
        )
        assertEquals(listOf(RunStatus.EXECUTED, RunStatus.EXECUTED), s.ledger.records().map { it.status })
    }

    @Test
    fun oncePerTripAllowsOneRunPerCarSessionAndAnotherInTheNext() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 30 car
                4000-6000/1000 gear park car
                4000-6000/1000 speed 0 car
                7000-9000/1000 gear drive car
                7000-9000/1000 speed 30 car
                10000-12000/1000 gear park car
                10000-12000/1000 speed 0 car
                12000 mark first-trip
                13000 link released s1
                14000 link up s2
                14000-16000/1000 gear drive car
                14000-16000/1000 speed 30 car
                17000-19000/1000 gear park car
                17000-19000/1000 speed 0 car
                19000 mark second-trip
                """,
            ),
        ).also { it.install(parkRule(cooldownMs = 0, oncePerTrip = true)) }
        s.runTo("first-trip")
        assertEquals(1, s.recorder.calls.size)
        val second = s.ledger.records()[1]
        assertEquals(RunStatus.HELD_BACK, second.status)
        assertEquals(HoldReason.ONCE_PER_TRIP, second.holdReason)
        s.explain("on-park").assertHas<Reason.AlreadyRanThisTrip>()

        s.runTo("second-trip")
        assertEquals("a new car session is a new trip", 2, s.recorder.calls.size)
        assertEquals(RunKey("on-park", "s2", 1), s.ledger.records().last().key)
    }

    // ------------------------------------------------------------------ conditions

    private fun conditionTimeline(
        extra: String,
        registry: SignalRegistry = SignalRegistry.standard(),
    ) = timeline(
        """
        0 link up s1
        $extra
        0-3000/1000 gear drive car
        0-3000/1000 speed 30 car
        4000-6000/1000 gear park car
        4000-6000/1000 speed 0 car
        6000 mark end
        """,
        registry,
    )

    private val fuelAbove20 = listOf(Condition.Expr("fuel_level > 20 %"))

    @Test
    fun aConditionOverAnUnknownSignalIsNotSatisfiedAndSaysWhy() = runTest {
        val s = ReplaySession(conditionTimeline("")).also { it.install(parkRule(conditions = fuelAbove20)) }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        val record = s.ledger.records().single()
        assertEquals(HoldReason.CONDITION_UNKNOWN, record.holdReason)
        assertTrue(record.detail, record.detail.contains("no fuel level data yet"))
        s.explain("on-park").also {
            assertEquals(Outcome.HELD_BACK, it.outcome)
            val unknown = it.reasons.filterIsInstance<Reason.ConditionUnknown>().single()
            assertEquals("fuel_level > 20 %", unknown.condition)
            assertTrue(unknown.why.contains("fuel level"))
        }
    }

    @Test
    fun aConditionThatIsFalseHoldsTheRunBackWithTheReadingsThatDecidedIt() = runTest {
        val s =
            ReplaySession(conditionTimeline("0 fuel_level 10 car")).also { it.install(parkRule(conditions = fuelAbove20)) }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        val record = s.ledger.records().single()
        assertEquals(HoldReason.CONDITION_FALSE, record.holdReason)
        assertTrue(record.detail, record.detail.contains("It only runs if the fuel level is above 20 % (fuel level is 10 %)."))
        s.explain("on-park").also {
            assertEquals("fuel_level > 20 %", it.reasons.filterIsInstance<Reason.ConditionFalse>().single().condition)
        }
    }

    @Test
    fun aConditionThatHoldsLetsTheRunThrough() = runTest {
        val s =
            ReplaySession(conditionTimeline("0 fuel_level 60 car")).also { it.install(parkRule(conditions = fuelAbove20)) }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
        s.explain("on-park").also {
            it.assertLacks<Reason.ConditionFalse>()
            it.assertLacks<Reason.ConditionUnknown>()
        }
    }

    @Test
    fun aStaleReadingMakesAConditionUnknownRatherThanUsingTheOldNumber() = runTest {
        // A signal that ages (not one cars send only on change), read once at 0 with a freshness of 1 s: stale by Park.
        val registry = SignalRegistry.standard().with(
            SignalDescriptor(
                SignalId("coolant_temp"), "Coolant temperature",
                ValueKind.NUMBER,
                SignalUnit.CELSIUS, freshnessMs = 1_000,
            ),
        )
        val s = ReplaySession(conditionTimeline("0 coolant_temp 60 car", registry), registry = registry).also {
            it.install(parkRule(conditions = listOf(Condition.Expr("coolant_temp > 20 °C"))))
        }
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        assertEquals(HoldReason.CONDITION_UNKNOWN, s.ledger.records().single().holdReason)
        assertTrue(s.ledger.records().single().detail.contains("too old"))
    }

    /** Fuel is sent when it changes: read once at the start of the trip it still counts, however short its freshness. */
    @Test
    fun aReadingTheCarSendsOnlyOnChangeStillDecidesAConditionLater() = runTest {
        val registry =
            SignalRegistry.standard().withFreshness(Signals.FUEL_LEVEL, 1_000)
        val s = ReplaySession(conditionTimeline("0 fuel_level 60 car"), registry = registry).also {
            it.install(parkRule(conditions = fuelAbove20))
        }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun conditionsCanUseUnitsAndBooleanOperators() = runTest {
        val s = ReplaySession(conditionTimeline("0 fuel_level 60 car\n0 night on car")).also {
            it.install(
                parkRule(
                    conditions = listOf(Condition.Expr("night and fuel_level >= 50 % and speed < 5 km/h")),
                )
            )
        }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
    }

    // ------------------------------------------------------------------ the last-moment checks

    @Test
    fun aSessionThatEndsBetweenTheEdgeAndTheRunDoesNotRun() = runTest {
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false).also {
            it.install(parkRule())
        }
        s.runTo("edge")
        s.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(HoldReason.SESSION_ENDED, record.holdReason)
        assertEquals(0, s.recorder.calls.size)
    }

    @Test
    fun aLinkThatDropsBetweenTheEdgeAndTheRunDoesNotRunAParkOnlyAction() = runTest {
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false).also {
            it.install(parkRule())
        }
        s.runTo("edge")
        s.monitor.onLink(LinkEvent.LinkDown("s1"))
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(HoldReason.POLICY_RESTRICTED, record.holdReason)
        assertEquals(0, s.recorder.calls.size)
    }

    @Test
    fun parkEvidenceThatGoesStaleBetweenTheEdgeAndTheRunDoesNotRun() = runTest {
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false).also {
            it.install(parkRule())
        }
        s.runTo("edge")
        s.clock.advance(2_500)
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(HoldReason.POLICY_RESTRICTED, record.holdReason)
        assertEquals("Park couldn't be confirmed.", record.detail)
    }

    @Test
    fun anAnyStateActionIsNotHeldBackByThePolicy() = runTest {
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false)
            .also { it.install(parkRule(allowance = Allowance.ANY_STATE)) }
        s.runTo("edge")
        s.runTo("moving")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.EXECUTED, record.status)
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun theDecisionSeenByTheExecutorIsTheOneJustBeforeTheAction() = runTest {
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), autoExecute = false).also {
            it.install(parkRule())
        }
        s.runTo("edge")
        s.executePending()
        val context = s.recorder.calls.single().context
        assertEquals(RunKey("on-park", "s1", 1), context.runKey)
        assertEquals("s1", context.sessionId)
        assertTrue(context.decision is dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision.VerifiedPark)
    }

    // ------------------------------------------------------------------ several actions

    private fun twoActionRule(second: ActionSpec = ActionSpec("send_notice", emptyMap())) =
        parkRule().copy(actions = listOf(ActionSpec("open_app", mapOf("app" to "a")), second))

    @Test
    fun theCarMovingDuringTheFirstActionStopsTheRestOfTheRun() = runTest {
        lateinit var session: ReplaySession
        val executor = RecordingActionExecutor { action ->
            if (action.command == "open_app") session.monitor.onSample(
                dev.quantumbagel.autobahn.vehicle.signals.SignalSample(
                    Signals.SPEED,
                    SignalValue.Numeric(8.0, SignalUnit.KM_PER_H),
                    dev.quantumbagel.autobahn.vehicle.CAR,
                    session.clock.nowMs(),
                ),
            )
            ActionResult.Done()
        }
        session =
            ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        session.install(twoActionRule())
        session.runTo("edge")
        val record = (session.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.PARTIAL, record.status)
        assertEquals(HoldReason.POLICY_RESTRICTED, record.holdReason)
        assertEquals(listOf("open_app"), executor.calls.map { it.action.command })
        assertTrue(record.actionResults.last().startsWith("send_notice: not run"))
    }

    @Test
    fun aFailingActionStopsTheRunAndIsRecorded() = runTest {
        val executor =
            RecordingActionExecutor { action -> if (action.command == "open_app") ActionResult.Failed("app not installed") else ActionResult.Done() }
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("edge")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.FAILED, record.status)
        assertEquals("app not installed", record.detail)
        assertEquals(1, executor.calls.size)
        assertEquals(Outcome.FAILED, s.explain("on-park").outcome)
    }

    @Test
    fun anActionThatFailsAfterAnotherSucceededIsPartial() = runTest {
        val executor = RecordingActionExecutor { action ->
            if (action.command == "send_notice") ActionResult.Failed("no display") else ActionResult.Done("ok")
        }
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("edge")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.PARTIAL, record.status)
        assertEquals(listOf("open_app: done (ok)", "send_notice: failed, no display"), record.actionResults)
    }

    @Test
    fun anExecutorThatThrowsIsRecordedAsAFailureNotPropagated() = runTest {
        val executor = RecordingActionExecutor { throw IllegalStateException("boom") }
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(parkRule())
        s.runTo("edge")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.FAILED, record.status)
        assertEquals("Something went wrong.", record.detail)
        assertTrue(record.actionResults.toString(), record.actionResults.single().contains("IllegalStateException: boom"))
    }

    // ------------------------------------------------------------------ explanations at rest

    @Test
    fun withNoCarSessionTheExplanationSaysSo() {
        val s = ReplaySession(timeline("0 mark start")).also { it.install(parkRule()) }
        s.explain("on-park").also {
            it.assertHas<Reason.NoCarSession>()
            assertEquals(Outcome.NEVER_FIRED, it.outcome)
        }
        assertNull(s.engine.explain("missing"))
    }

    @Test
    fun everyReasonHasWordsAndTheLinesIncludeTheLastRun() = runTest {
        val s = ReplaySession(fixture("acceptance-drive-light-gap-park")).also { it.install(parkRule()) }
        s.runTo("fired")
        val lines = s.explain("on-park").lines()
        assertEquals("Ran when you parked.", lines.first())
        assertTrue(lines.toString(), lines.any { it.startsWith("Already ran.") })
        assertTrue(lines.toString(), lines.any { it == "Ran recently. It can run again in 1 min." })
        listOf(
            Reason.Unapproved, Reason.Paused, Reason.NoCarSession, Reason.Armed, Reason.DwellPending(5),
            Reason.NotArmed(NotArmedCause.PARK_NOT_OBSERVED), Reason.NotArmed(NotArmedCause.OTHER_SIDE_NOT_OBSERVED),
            Reason.NotArmed(NotArmedCause.NO_SESSION), Reason.AlreadyRanThisTrip(RunKey("r", "s", 1)),
            Reason.ConditionFalse("c", "d"), Reason.ConditionUnknown("c", "w"),
        ).forEach { assertTrue(it.text.isNotBlank()) }
    }
}
