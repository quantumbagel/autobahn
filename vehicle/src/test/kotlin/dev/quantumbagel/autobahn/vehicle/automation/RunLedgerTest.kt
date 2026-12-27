// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class RunLedgerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = RunKey("r", "s1", 1)

    private fun record(k: RunKey = key, at: Long = 100) = RunRecord(k, 1, at, RunStatus.CLAIMED, why = "edge")

    @Test
    fun aKeyCanBeClaimedOnlyOnce() {
        val ledger = InMemoryRunLedger()
        assertTrue(ledger.claim(record()) is ClaimResult.Claimed)
        val second = ledger.claim(record(at = 999))
        assertTrue(second is ClaimResult.Duplicate)
        assertEquals(100L, (second as ClaimResult.Duplicate).existing.claimedAtMs)
        assertEquals(1, ledger.records().size)
    }

    @Test
    fun aRunGoesClaimedExecutingFinishedAndNeverBackwards() {
        val ledger = InMemoryRunLedger()
        ledger.claim(record())
        assertTrue(ledger.begin(key) is TransitionResult.Done)
        assertEquals(RunStatus.EXECUTING, ledger.get(key)!!.status)
        assertTrue("it cannot begin twice", ledger.begin(key) is TransitionResult.WrongState)
        val done = ledger.finish(
            key,
            RunStatus.EXECUTED,
            200,
            actionResults = listOf("open_app: done")
        ) as TransitionResult.Done
        assertEquals(200L, done.record.finishedAtMs)
        assertEquals(listOf("open_app: done"), done.record.actionResults)
        assertTrue(
            "a finished run cannot be finished again",
            ledger.finish(key, RunStatus.FAILED, 300) is TransitionResult.WrongState
        )
        assertTrue(ledger.begin(key) is TransitionResult.WrongState)
        assertEquals(TransitionResult.NotFound, ledger.begin(RunKey("x", "y", 1)))
    }

    @Test
    fun finishedStatusesOnly() {
        val ledger = InMemoryRunLedger()
        ledger.claim(record())
        try {
            ledger.finish(key, RunStatus.EXECUTING, 1)
            throw AssertionError("expected an IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // fine
        }
    }

    @Test
    fun theNextEdgeSequenceCountsPerRuleAndSession() {
        val ledger = InMemoryRunLedger()
        assertEquals(1, ledger.nextEdge("r", "s1"))
        ledger.claim(record(RunKey("r", "s1", 1)))
        ledger.claim(record(RunKey("r", "s1", 2)))
        ledger.claim(record(RunKey("r", "s2", 1)))
        ledger.claim(record(RunKey("other", "s1", 5)))
        assertEquals(3, ledger.nextEdge("r", "s1"))
        assertEquals(2, ledger.nextEdge("r", "s2"))
        assertEquals(6, ledger.nextEdge("other", "s1"))
    }

    @Test
    fun unfinishedRecordsAreInterruptedAndNeverRunAgain() {
        val ledger = InMemoryRunLedger()
        ledger.claim(record(RunKey("r", "s1", 1)))
        ledger.claim(record(RunKey("r", "s1", 2)))
        ledger.begin(RunKey("r", "s1", 2))
        ledger.claim(record(RunKey("r", "s1", 3)))
        ledger.finish(RunKey("r", "s1", 3), RunStatus.EXECUTED, 5)
        assertEquals(2, ledger.interruptUnfinished(500))
        listOf(1, 2).forEach {
            val r = ledger.get(RunKey("r", "s1", it))!!
            assertEquals(if (it == 1) RunStatus.HELD_BACK else RunStatus.FAILED, r.status)
            assertEquals(it == 2, r.status.counts)
            assertEquals(HoldReason.INTERRUPTED, r.holdReason)
        }
        assertEquals(RunStatus.EXECUTED, ledger.get(RunKey("r", "s1", 3))!!.status)
        assertEquals(0, ledger.interruptUnfinished(600))
        assertTrue(ledger.begin(RunKey("r", "s1", 1)) is TransitionResult.WrongState)
    }

    @Test
    fun heldBackRunsDoNotCountForCooldownAndOncePerTrip() {
        assertFalse(RunStatus.HELD_BACK.counts)
        assertTrue(
            listOf(
                RunStatus.CLAIMED,
                RunStatus.EXECUTING,
                RunStatus.EXECUTED,
                RunStatus.PARTIAL,
                RunStatus.FAILED,
                RunStatus.EXECUTED_REDUCED
            ).all { it.counts })
    }

    // ------------------------------------------------------------------ file ledger

    private fun open(path: java.nio.file.Path) = (FileRunLedger.open(path, ManualClock(0)) as LedgerOpen.Opened).ledger

    @Test
    fun theFileLedgerSurvivesAReopenWithEveryField() {
        val path = folder.root.toPath().resolve("ledger/runs.json")
        val ledger = open(path)
        ledger.claim(record())
        ledger.begin(key)
        ledger.finish(
            key,
            RunStatus.PARTIAL,
            250,
            HoldReason.POLICY_RESTRICTED,
            "moved",
            listOf("a: done", "b: not run")
        )
        ledger.claim(record(RunKey("r", "s1", 2), at = 300))

        val reopened = open(path)
        assertEquals(ledger.records(), reopened.records())
        assertEquals(RunStatus.PARTIAL, reopened.get(key)!!.status)
        assertEquals(3, reopened.nextEdge("r", "s1"))
        assertTrue(
            "a key claimed before the restart is still claimed",
            reopened.claim(record()) is ClaimResult.Duplicate
        )
        assertTrue(Files.readString(path).contains("\"schemaVersion\": 1"))
    }

    @Test
    fun everyWriteIsAtomicAndLeavesNoTemporaryFileBehind() {
        val dir = folder.newFolder("atomic").toPath()
        val path = dir.resolve("runs.json")
        val ledger = open(path)
        repeat(5) { ledger.claim(record(RunKey("r", "s1", it + 1))) }
        assertEquals(listOf("runs.json"), Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun aMissingFileOpensEmptyAndIsNotCreatedUntilSomethingIsClaimed() {
        val path = folder.root.toPath().resolve("none.json")
        val ledger = open(path)
        assertEquals(emptyList<RunRecord>(), ledger.records())
        assertFalse(Files.exists(path))
    }

    @Test
    fun anUnreadableFileIsNeverDeletedAndNeverGuessedAt() {
        val path = folder.newFile("bad.json").toPath()
        Files.writeString(path, "this is not a ledger")
        val result = FileRunLedger.open(path, ManualClock(0)) as LedgerOpen.Recovered
        assertEquals("this is not a ledger", Files.readString(result.keptAs!!))
        assertEquals(emptyList<RunRecord>(), result.ledger.records())

        val future = folder.newFile("future.json").toPath()
        Files.writeString(future, "{\"schemaVersion\":9,\"records\":[]}")
        val unsupported = FileRunLedger.open(future, ManualClock(0)) as LedgerOpen.Recovered
        assertTrue(unsupported.problem.contains("9"))
        assertEquals("{\"schemaVersion\":9,\"records\":[]}", Files.readString(unsupported.keptAs!!))
    }

    @Test
    fun ifTheClaimCannotBeStoredNothingIsClaimedAndNothingMayRun() {
        // The parent of the ledger path is a regular file, so the directory cannot be created.
        val blocker = folder.newFile("blocker").toPath()
        val ledger = open(blocker.resolve("runs.json"))
        val result = ledger.claim(record())
        assertTrue(result is ClaimResult.Unavailable)
        assertNull(ledger.get(key))
        assertEquals(emptyList<RunRecord>(), ledger.records())
    }
}
