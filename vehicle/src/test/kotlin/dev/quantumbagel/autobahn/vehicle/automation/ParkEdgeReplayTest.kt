// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.ParkBasis
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * "Whenever I park", replayed from synthetic timelines. The trigger fires when the policy decision becomes verified
 * Park after driving was positively observed earlier in the same car session and since the rule last fired, and the
 * Park evidence has persisted for the dwell.
 */
class ParkEdgeReplayTest {

    private fun session(
        name: String, rule: AutomationRule = parkRule(), autoExecute: Boolean = true, cooldownMs: Long = AutomationEngine.COOLDOWN_MS,
    ) = ReplaySession(fixture(name), autoExecute = autoExecute, cooldownMs = cooldownMs).also { it.install(rule) }

    // ------------------------------------------------------------------ the acceptance replay

    @Test
    fun driveStopAtALightSensorGapVerifiedParkRepeatedParkRunsExactlyOnceAndEveryPhaseIsExplained() = runTest {
        val s = session("acceptance-drive-light-gap-park")

        // Phase 1: driving. Armed, and the Park-only action would be refused right now.
        s.runTo("driving")
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), s.monitor.decision.value)
        s.explain("on-park").also {
            assertEquals(Outcome.NEVER_FIRED, it.outcome)
            it.assertHas<Reason.Armed>()
            it.assertHas<Reason.PolicyRestricted>()
            it.assertLacks<Reason.SignalUnknown>()
            it.assertLacks<Reason.NotArmed>()
        }
        assertEquals(0, s.recorder.calls.size)

        // Phase 2: stopped at a light. Zero speed, gear still Drive: not Park, not a firing, still armed.
        s.runTo("light")
        assertEquals(DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK), s.monitor.decision.value)
        s.explain("on-park").also {
            it.assertHas<Reason.Armed>()
            it.assertHas<Reason.PolicyRestricted>()
            it.assertLacks<Reason.SignalUnknown>()
        }
        assertEquals(0, s.recorder.calls.size)

        // Phase 3: sensor gap. Neither driving nor parked; it does not fire and does not disarm.
        s.runTo("gap")
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), s.monitor.decision.value)
        s.explain("on-park").also {
            it.assertHas<Reason.Armed>()
            it.assertHas<Reason.SignalUnknown>()
            it.assertHas<Reason.PolicyRestricted>()
        }
        assertEquals(0, s.recorder.calls.size)

        // Phase 4a: Park is back, but has not yet persisted for the dwell.
        s.runTo("dwell")
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), s.monitor.decision.value)
        s.explain("on-park").also {
            assertEquals(Reason.DwellPending(500), it.reasons.filterIsInstance<Reason.DwellPending>().single())
            it.assertLacks<Reason.SignalUnknown>()
            it.assertLacks<Reason.PolicyRestricted>()
        }
        assertEquals(0, s.recorder.calls.size)

        // Phase 4b: the dwell has elapsed: it fires, once.
        s.runTo("fired")
        assertEquals(1, s.recorder.calls.size)
        assertEquals("open_app", s.recorder.calls.single().action.command)
        s.explain("on-park").also {
            assertEquals(Outcome.RAN, it.outcome)
            assertEquals(RunStatus.EXECUTED, it.lastRun!!.status)
            assertEquals(RunKey("on-park", "s1", 1), it.lastRun.key)
            assertTrue(it.has<Reason.NotArmed>())
            assertEquals(
                Reason.NotArmed(NotArmedCause.ALREADY_FIRED),
                it.reasons.filterIsInstance<Reason.NotArmed>().single()
            )
            assertEquals(Reason.CooldownActive(86_000), it.reasons.filterIsInstance<Reason.CooldownActive>().single())
        }

        // Phase 5: repeated Park samples do not fire again.
        s.runTo("repeated")
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), s.monitor.decision.value)
        assertEquals(1, s.recorder.calls.size)
        assertEquals(1, s.ledger.records().size)
        s.explain("on-park").also {
            assertEquals(Outcome.RAN, it.outcome)
            it.assertHas<Reason.NotArmed>()
        }
    }

    // ------------------------------------------------------------------ the other required replays

    @Test
    fun aGapThenDataResumingWhileStillDrivingNeverFires() = runTest {
        val s = session("gap-then-resume-driving")
        s.runTo("gap")
        s.explain("on-park").also {
            it.assertHas<Reason.SignalUnknown>()
            it.assertHas<Reason.Armed>()
        }
        s.runTo("resumed")
        assertEquals(0, s.recorder.calls.size)
        assertEquals(emptyList<RunRecord>(), s.ledger.records())
        s.explain("on-park").assertHas<Reason.Armed>()
    }

    @Test
    fun connectingToAnAlreadyParkedCarIsNotAParkingEvent() = runTest {
        val s = session("connect-while-parked")
        s.runTo("parked")
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), s.monitor.decision.value)
        s.explain("on-park").also {
            assertEquals(
                Reason.NotArmed(NotArmedCause.DRIVING_NOT_OBSERVED),
                it.reasons.filterIsInstance<Reason.NotArmed>().single()
            )
        }
        s.runTo("end")
        assertEquals(0, s.recorder.calls.size)
        assertEquals(emptyList<RunRecord>(), s.ledger.records())
    }

    @Test
    fun aCarThatWasParkedAtConnectFiresOnTheFirstRealParkingAfterDriving() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear park car
                4000-6000/1000 gear drive car
                4000-6000/1000 speed 30 car
                7000-9000/1000 gear park car
                7000-9000/1000 speed 0 car
                9000 mark end
                """,
            ),
        ).also { it.install(parkRule()) }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
        assertEquals(RunKey("on-park", "s1", 1), s.ledger.records().single().key)
    }

    @Test
    fun parkDriveParkFiresOncePerParkingAndNotForTheInitialPark() = runTest {
        val s = session("park-drive-park", cooldownMs = 5_000)
        s.runTo("connected-parked")
        assertEquals(0, s.recorder.calls.size)
        s.runTo("drove")
        assertEquals(0, s.recorder.calls.size)
        s.runTo("first-park")
        assertEquals(1, s.recorder.calls.size)
        s.runTo("first-park-settled")
        assertEquals(1, s.recorder.calls.size)
        s.runTo("drove-again")
        assertEquals(1, s.recorder.calls.size)
        s.explain("on-park").assertHas<Reason.Armed>()
        s.runTo("second-park")
        assertEquals(2, s.recorder.calls.size)
        assertEquals(listOf(RunKey("on-park", "s1", 1), RunKey("on-park", "s1", 2)), s.ledger.records().map { it.key })
        assertTrue(s.ledger.records().all { it.status == RunStatus.EXECUTED })
    }

    @Test
    fun aRuleForOneTimeRunsAtTheFirstParkingAndPausesItselfForTheSecond() = runTest {
        val s = session("park-drive-park", parkRule().copy(once = true), cooldownMs = 0)
        s.runTo("connected-parked")
        assertTrue("waiting for a parking isn't one", s.engine.rule("on-park")!!.isActive)
        s.runTo("first-park")
        assertEquals(1, s.recorder.calls.size)
        assertTrue(s.engine.rule("on-park")!!.let { it.paused && it.isApproved })
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
    }

    /** What a person approved is known by this text. A field added to it would turn off every automation there is. */
    @Test
    fun rulesApprovedByAnEarlierVersionStayApproved() {
        val then = """{"trigger":{"type":"became_parked","dwellMs":1000},"conditions":[{"type":"while","state":"PARKED"}],""" +
                """"actions":[{"command":"open_app","parameters":{"app":"example","pane":"right"}}],"once":false}"""
        val digest = MessageDigest.getInstance("SHA-256").digest(then.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(digest, parkRule().fingerprint)
    }

    @Test
    fun parkFlappingWithinTheDwellNeverFiresButAStablePark() = runTest {
        val s = session("park-flapping-within-dwell")
        s.runTo("flapped")
        assertEquals(0, s.recorder.calls.size)
        s.runTo("settled")
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun theDwellIsConfigurable() = runTest {
        // No dwell: each of the four brief Parks that follow driving fires.
        val none = session("park-flapping-within-dwell", parkRule(dwellMs = 0), cooldownMs = 0)
        none.runTo("flapped")
        assertEquals(4, none.recorder.calls.size)

        // A 3 s dwell: the stable Park from 8 s fires at 11 s, not before.
        val three = session("park-flapping-within-dwell", parkRule(dwellMs = 3_000))
        three.runTo("flapped")
        three.advanceTo(10_900)
        assertEquals(0, three.recorder.calls.size)
        three.advanceTo(11_000)
        assertEquals(1, three.recorder.calls.size)

        // A 5 s dwell never completes within the 4 s of stable Park the fixture has.
        val five = session("park-flapping-within-dwell", parkRule(dwellMs = 5_000))
        five.runTo("settled")
        assertEquals(0, five.recorder.calls.size)
    }

    @Test
    fun aProcessRestartBetweenTheEdgeAndRepeatedSamplesStillRunsOnce() = runTest {
        val s = session("restart-after-edge", cooldownMs = 5_000)
        s.runTo("fired")
        assertEquals(1, s.recorder.calls.size)
        val before = s.engine

        s.runTo("repeated")
        assertTrue("the engine really was rebuilt", before !== s.engine)
        assertEquals("repeated Park samples after the restart do not run it again", 1, s.recorder.calls.size)
        assertEquals(1, s.ledger.records().size)
        s.explain("on-park").assertHas<Reason.NotArmed>()

        // A genuine second drive-then-park in the same session is edge 2: the sequence continues from the ledger.
        s.runTo("second-edge")
        assertEquals(2, s.recorder.calls.size)
        assertEquals(listOf(RunKey("on-park", "s1", 1), RunKey("on-park", "s1", 2)), s.ledger.records().map { it.key })
    }

    @Test
    fun theCarStartingToMoveBetweenTheTriggerAndTheExecutionStopsTheRunAndSaysWhy() = runTest {
        val s = session("moving-between-trigger-and-execution", autoExecute = false)
        s.runTo("edge")
        assertEquals("the edge fired and is waiting to run", 1, s.pending.size)
        assertEquals(RunStatus.CLAIMED, s.ledger.records().single().status)

        s.runTo("moving")
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), s.monitor.decision.value)

        val outcomes = s.executePending()
        val record = (outcomes.single() as RunOutcome.Finished).record
        assertEquals(RunStatus.HELD_BACK, record.status)
        assertEquals(HoldReason.POLICY_RESTRICTED, record.holdReason)
        assertEquals("The car wasn't in Park.", record.detail)
        assertEquals("nothing was executed", 0, s.recorder.calls.size)

        s.explain("on-park").also {
            assertEquals(Outcome.HELD_BACK, it.outcome)
            assertEquals(HoldReason.POLICY_RESTRICTED, it.lastRun!!.holdReason)
        }
    }

    @Test
    fun aRuleThatIsPausedOrWhoseCarLeftStopsAfterTheActionThatWasRunning() = runTest {
        suspend fun run(once: Boolean = false, meanwhile: (ReplaySession) -> Unit): Pair<Int, RunRecord> {
            lateinit var session: ReplaySession
            var calls = 0
            val executor = object : ActionExecutor {
                override suspend fun execute(action: ActionSpec, context: ActionContext, position: ActionPosition): ActionResult {
                    if (++calls == 1) meanwhile(session)
                    return ActionResult.Done()
                }
            }
            session = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
            val rule = parkRule(conditions = emptyList())
            session.install(rule.copy(actions = rule.actions + rule.actions, once = once))
            session.runTo("edge")
            return calls to (session.engine.execute(session.pending.single()) as RunOutcome.Finished).record.also { assertEquals(it.status == RunStatus.PARTIAL, calls == 1) }
        }
        assertEquals(HoldReason.RULE_CHANGED, run { it.engine.pause("on-park") }.second.holdReason)
        assertEquals(HoldReason.RULE_CHANGED, run { it.engine.delete("on-park") }.second.holdReason)
        assertEquals(HoldReason.RULE_CHANGED, run(once = true) { it.engine.pause("on-park") }.second.holdReason)
        assertEquals(HoldReason.SESSION_ENDED, run { it.monitor.onLink(LinkEvent.SurfaceReleased("s1")) }.second.holdReason)
        assertEquals("one that runs once pauses itself and still does all of it", RunStatus.EXECUTED, run(once = true) { }.second.status)
    }

    @Test
    fun waitingWorkBelongsToThisRunAndRecreatingTheRuleStartsWithNoHistory() = runTest {
        val s = session("moving-between-trigger-and-execution")
        s.runTo("edge")
        val pending = s.recorder.calls.single().context
        assertTrue(pending.current())
        s.engine.pause("on-park")
        s.engine.resume("on-park")
        assertTrue("resuming mustn't revive queued playback", !pending.current())
        s.engine.delete("on-park")
        s.install(parkRule())
        val replacement = s.explain("on-park")
        assertEquals(Outcome.NEVER_FIRED, replacement.outcome)
        replacement.assertLacks<Reason.CooldownActive>()
    }

    @Test
    fun theSameFiringCannotBeRunTwice() = runTest {
        val s = session("moving-between-trigger-and-execution", autoExecute = false)
        // Same timeline, but stop at the edge, before the car moves.
        s.runTo("edge")
        val run = s.pending.single()
        val first = s.engine.execute(run)
        assertEquals(RunStatus.EXECUTED, (first as RunOutcome.Finished).record.status)
        val second = s.engine.execute(run)
        assertTrue(second is RunOutcome.Duplicate)
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun aClaimedRunFoundAfterACrashIsInterruptedNotRerun() = runTest {
        val s = session("moving-between-trigger-and-execution", autoExecute = false)
        s.runTo("edge")
        val run = s.pending.single()
        // The process "dies" here: a new engine comes up on the same ledger.
        AutomationEngine(s.registry, s.monitor, s.ledger, s.executor, s.clock, s.engine.rules())
        assertEquals(RunStatus.HELD_BACK, s.ledger.get(run.key)!!.status)
        assertEquals(HoldReason.INTERRUPTED, s.ledger.get(run.key)!!.holdReason)
        assertTrue(s.engine.execute(run) is RunOutcome.Duplicate)
        assertEquals(0, s.recorder.calls.size)
    }

    @Test
    fun anEdgeCannotFireTwiceFromTheSameSamples() = runTest {
        val s = session("acceptance-drive-light-gap-park")
        s.runTo("fired")
        repeat(10) { s.engine.tick() }
        assertEquals(1, s.recorder.calls.size)
        assertEquals(1, s.ledger.records().size)
    }

    // ------------------------------------------------------------------ sessions

    @Test
    fun aNewCarSessionStartsDisarmed() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 30 car
                4000-6000/1000 gear park car
                4000-6000/1000 speed 0 car
                6000 mark first
                7000 link released s1
                8000 link up s2
                8000-12000/1000 gear park car
                8000-12000/1000 speed 0 car
                12000 mark second-session-parked
                """,
            ),
        ).also { it.install(parkRule()) }
        s.runTo("first")
        assertEquals(1, s.recorder.calls.size)
        s.runTo("second-session-parked")
        assertEquals("parked at the start of a new session is not a parking event", 1, s.recorder.calls.size)
        s.explain("on-park").assertHas<Reason.NotArmed>()
    }

    @Test
    fun drivingBeforeTheLastFiringDoesNotCountForTheNextOne() = runTest {
        // Drive, park (fires), park again after a gap with no driving in between: a second firing needs driving.
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear drive car
                0-3000/1000 speed 30 car
                4000-6000/1000 gear park car
                4000-6000/1000 speed 0 car
                9000-12000/1000 gear park car
                9000-12000/1000 speed 0 car
                12000 mark end
                """,
            ),
            cooldownMs = 0,
        ).also { it.install(parkRule()) }
        s.runToEnd()
        assertEquals(1, s.recorder.calls.size)
    }

    @Test
    fun aStopWithNoGearReportedIsParkOnlyThroughTheBrakePath() = runTest {
        val s = ReplaySession(
            timeline(
                """
                0 link up s1
                0-3000/1000 gear unknown:not_reported car
                0-3000/1000 speed 30 car
                4000-8000/1000 gear unknown:not_reported car
                4000-8000/1000 speed 0 car
                4000-8000/1000 parking_brake off car
                8000 mark brake-off
                9000-12000/1000 gear unknown:not_reported car
                9000-12000/1000 speed 0 car
                9000-12000/1000 parking_brake on car
                12000 mark brake-on
                """,
            ),
        ).also { it.install(parkRule()) }
        s.runTo("brake-off")
        assertEquals("stopped without the brake is not parked", 0, s.recorder.calls.size)
        s.runTo("brake-on")
        assertEquals(1, s.recorder.calls.size)
    }
}
