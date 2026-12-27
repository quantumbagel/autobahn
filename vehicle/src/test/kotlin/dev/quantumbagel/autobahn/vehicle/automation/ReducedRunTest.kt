// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import kotlinx.coroutines.test.runTest
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/** [ActionResult.Partial]: an action carried out in a reduced form is a run, not a failure and not a full success. */
class ReducedRunTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val shortcut = "placed as a shortcut: App windows is off"

    private fun twoActionRule(cooldownMs: Long = 0, oncePerTrip: Boolean = false) = parkRule(
        cooldownMs = cooldownMs, oncePerTrip = oncePerTrip,
    ).copy(actions = listOf(ActionSpec("open_app", mapOf("app" to "a")), ActionSpec("send_notice", emptyMap())))

    private fun session(executor: ActionExecutor, rule: AutomationRule) =
        ReplaySession(fixture("park-drive-park"), executor = executor, rules = emptyList()).also { it.install(rule) }

    private fun partialOpen() = RecordingActionExecutor { action ->
        if (action.command == "open_app") ActionResult.Partial(shortcut) else ActionResult.Done()
    }

    @Test
    fun aReducedActionIsRecordedAsAReducedRunAndTheNextActionStillRuns() = runTest {
        val executor = partialOpen()
        val s = ReplaySession(fixture("park-drive-park"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("first-park-settled")
        val record = (s.executePending().single() as RunOutcome.Finished).record

        assertEquals(RunStatus.EXECUTED_REDUCED, record.status)
        assertEquals(listOf("open_app", "send_notice"), executor.calls.map { it.action.command })
        assertEquals(
            listOf("open_app: done in a reduced form ($shortcut)", "send_notice: done"),
            record.actionResults,
        )
        assertEquals(shortcut, record.detail)
        assertEquals(null, record.holdReason)
        assertTrue(record.status.isFinished)
    }

    @Test
    fun aFullyDoneRunIsStillExecutedAndOnlyAReducedActionChangesTheStatus() = runTest {
        val s =
            ReplaySession(fixture("park-drive-park"), executor = RecordingActionExecutor { ActionResult.Done("ok") })
        s.install(twoActionRule())
        s.runToEnd()
        assertEquals(listOf(RunStatus.EXECUTED, RunStatus.EXECUTED), s.ledger.records().map { it.status })
    }

    @Test
    fun aReducedRunCountsForCooldown() = runTest {
        val s = session(partialOpen(), twoActionRule(cooldownMs = 60_000))
        s.runToEnd()
        val records = s.ledger.records()
        assertEquals(listOf(RunStatus.EXECUTED_REDUCED, RunStatus.HELD_BACK), records.map { it.status })
        assertEquals(HoldReason.COOLDOWN, records[1].holdReason)
        s.explain("on-park").also {
            assertEquals(Outcome.HELD_BACK, it.outcome)
            assertTrue(it.has<Reason.CooldownActive>())
        }
    }

    @Test
    fun aReducedRunCountsForOncePerTrip() = runTest {
        val s = session(partialOpen(), twoActionRule(oncePerTrip = true))
        s.runToEnd()
        val records = s.ledger.records()
        assertEquals(listOf(RunStatus.EXECUTED_REDUCED, RunStatus.HELD_BACK), records.map { it.status })
        assertEquals(HoldReason.ONCE_PER_TRIP, records[1].holdReason)
        assertTrue(s.explain("on-park").has<Reason.AlreadyRanThisTrip>())
    }

    @Test
    fun aReducedActionIsNeverRepeatedToFinishTheJob() = runTest {
        val executor = partialOpen()
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("edge")
        val run = s.pending.single()
        s.engine.execute(run)
        assertTrue("a second execution of the same firing is refused", s.engine.execute(run) is RunOutcome.Duplicate)
        assertEquals(2, executor.calls.size)
    }

    @Test
    fun aFailureAfterAReducedActionIsStillAPartialRunThatStoppedPartWay() = runTest {
        val executor = RecordingActionExecutor { action ->
            if (action.command == "open_app") ActionResult.Partial(shortcut) else ActionResult.Failed("no display")
        }
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("edge")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.PARTIAL, record.status)
        assertEquals("no display", record.detail)
        assertEquals(
            listOf("open_app: done in a reduced form ($shortcut)", "send_notice: failed, no display"),
            record.actionResults,
        )
        assertEquals(Outcome.FAILED, s.explain("on-park").outcome)
    }

    @Test
    fun aReducedFirstActionDoesNotStopAParkOnlyRunWhileParkHolds() = runTest {
        val executor = RecordingActionExecutor { ActionResult.Partial(shortcut) }
        val s = ReplaySession(fixture("moving-between-trigger-and-execution"), executor = executor, autoExecute = false)
        s.install(twoActionRule())
        s.runTo("edge")
        val record = (s.executePending().single() as RunOutcome.Finished).record
        assertEquals(RunStatus.EXECUTED_REDUCED, record.status)
        assertEquals(2, executor.calls.size)
        assertEquals("$shortcut $shortcut", record.detail)
    }

    @Test
    fun theExplanationSaysTheRunWasReducedWithACodeAndAPlainSentence() = runTest {
        val s = ReplaySession(fixture("park-drive-park"), executor = partialOpen())
        s.install(twoActionRule())
        s.runTo("first-park-settled")
        val explanation = s.explain("on-park")

        assertEquals(Outcome.RAN_REDUCED, explanation.outcome)
        assertEquals("ran_reduced", explanation.outcome.wire)
        assertEquals("Ran, but not completely.", explanation.outcome.sentence)
        val line = explanation.lines().first()
        assertTrue(line, line.startsWith("Ran when you parked, but not completely."))
        assertTrue(line, line.contains(shortcut))
        assertEquals(RunStatus.EXECUTED_REDUCED, explanation.lastRun!!.status)
    }

    // ------------------------------------------------------------------ outcome codes

    @Test
    fun theOutcomeCodesAreStableUniqueAndTheirSentencesAreProse() {
        assertEquals(
            listOf("never_fired", "in_progress", "ran", "ran_reduced", "failed", "held_back"),
            Outcome.entries.map { it.wire },
        )
        assertEquals(Outcome.entries.size, Outcome.entries.map { it.wire }.distinct().size)
        Outcome.entries.forEach {
            assertTrue(it.sentence, it.sentence.isNotBlank() && !it.sentence.contains('_'))
            assertTrue(it.sentence, Outcome.entries.none { o -> o.sentence.contains(o.name) })
        }
    }

    // ------------------------------------------------------------------ ledger

    @Test
    fun theReducedStatusIsFinishedAndCountsAndIsNotThePartialStatus() {
        assertTrue(RunStatus.EXECUTED_REDUCED.isFinished)
        assertTrue(RunStatus.EXECUTED_REDUCED.counts)
        assertTrue(RunStatus.EXECUTED_REDUCED != RunStatus.PARTIAL)
    }

    @Test
    fun carriedOutIsTrueOnlyForRunsWhoseActionsAllRan() {
        assertEquals(
            setOf(RunStatus.EXECUTED, RunStatus.EXECUTED_REDUCED),
            RunStatus.entries.filter { it.carriedOut }.toSet(),
        )
    }

    @Test
    fun aReducedRunSurvivesAReopenAndTheSchemaStaysAtOne() {
        val path = folder.root.toPath().resolve("runs.json")
        val key = RunKey("r", "s1", 1)
        val ledger = (FileRunLedger.open(path, ManualClock(0)) as LedgerOpen.Opened).ledger
        ledger.claim(RunRecord(key, 1, 100, RunStatus.CLAIMED, why = "edge"))
        ledger.begin(key)
        ledger.finish(
            key,
            RunStatus.EXECUTED_REDUCED,
            200,
            detail = "open_app: $shortcut",
            actionResults = listOf("open_app: x")
        )

        val reopened = (FileRunLedger.open(path, ManualClock(0)) as LedgerOpen.Opened).ledger
        assertEquals(ledger.records(), reopened.records())
        assertEquals(RunStatus.EXECUTED_REDUCED, reopened.get(key)!!.status)
        assertTrue(Files.readString(path).contains("\"schemaVersion\": 1"))
        assertEquals(0, reopened.interruptUnfinished(500))
        assertTrue(reopened.claim(RunRecord(key, 1, 999, RunStatus.CLAIMED, why = "edge")) is ClaimResult.Duplicate)
    }

    @Test
    fun aLedgerWrittenBeforeTheReducedStatusExistedStillLoads() {
        val path = folder.root.toPath().resolve("old.json")
        Files.writeString(
            path,
            """
            {"schemaVersion":1,"records":[
              {"key":{"ruleId":"r","sessionId":"s1","edge":1},"ruleRevision":1,"claimedAtMs":100,"status":"EXECUTED","why":"edge","finishedAtMs":150,"actionResults":["open_app: done"]},
              {"key":{"ruleId":"r","sessionId":"s1","edge":2},"ruleRevision":1,"claimedAtMs":200,"status":"PARTIAL","why":"edge","holdReason":"POLICY_RESTRICTED","detail":"moved","finishedAtMs":250},
              {"key":{"ruleId":"r","sessionId":"s1","edge":3},"ruleRevision":1,"claimedAtMs":300,"status":"HELD_BACK","why":"edge","holdReason":"COOLDOWN","finishedAtMs":300}
            ]}
            """.trimIndent(),
        )
        val opened = FileRunLedger.open(path, ManualClock(0))
        assertTrue("$opened", opened is LedgerOpen.Opened)
        val ledger = (opened as LedgerOpen.Opened).ledger
        assertEquals(
            listOf(RunStatus.EXECUTED, RunStatus.PARTIAL, RunStatus.HELD_BACK),
            ledger.records().map { it.status },
        )
        assertFalse(ledger.records().any { it.status == RunStatus.EXECUTED_REDUCED })
        assertEquals(4, ledger.nextEdge("r", "s1"))
    }
}
