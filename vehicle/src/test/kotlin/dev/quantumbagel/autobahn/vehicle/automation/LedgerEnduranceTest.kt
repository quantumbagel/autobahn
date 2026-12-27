// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.DryRun
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class LedgerEnduranceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun edge(n: Int, rule: String = "r") =
        RunRecord(RunKey(rule, "trip", n), 1, n.toLong(), RunStatus.CLAIMED, "edge")

    @Test
    fun retainedStatePlateausEvenWithAnOpenRunAndNoDisconnect() {
        val ledger = InMemoryRunLedger()
        ledger.claim(edge(1))
        ledger.begin(edge(1).key)
        for (n in 2..50_000) {
            val record = edge(n)
            assertTrue(ledger.claim(record) is ClaimResult.Claimed)
            val status = if (n % 1000 == 2) RunStatus.EXECUTED_REDUCED else RunStatus.HELD_BACK
            assertTrue(ledger.finish(record.key, status, n.toLong()) is TransitionResult.Done)
            assertTrue(ledger.records().size <= 53)
        }
        assertEquals(50_001, ledger.nextEdge("r", "trip"))
        assertEquals(listOf(1, 2, 49_002), ledger.records().filter { it.status.counts }.map { it.key.edge })
        assertTrue(ledger.finish(edge(1).key, RunStatus.PARTIAL, 50_001) is TransitionResult.Done)
        assertNull(ledger.get(edge(100).key))
        assertTrue(ledger.claim(edge(100)) is ClaimResult.Duplicate)
        assertEquals(TransitionResult.NotFound, ledger.begin(edge(100).key))
    }

    @Test
    fun aCompactedTripRejectsOldClaimsAcrossReopensAndAFailedWrite() {
        val path = folder.root.toPath().resolve("ledger.json")
        val files = FaultyFiles()
        fun open() = (FileRunLedger.open(path, ManualClock(), files, RunRetention(0)) as LedgerOpen.Opened).ledger
        var ledger = open()
        for (n in 1..100) {
            assertTrue(ledger.claim(edge(n)) is ClaimResult.Claimed)
            val status = if (n == 3) RunStatus.EXECUTED_REDUCED else RunStatus.HELD_BACK
            assertTrue(ledger.finish(edge(n).key, status, n.toLong()) is TransitionResult.Done)
            ledger = open()
            assertEquals(n + 1, ledger.nextEdge("r", "trip"))
            assertTrue(ledger.records().size <= 2)
            assertTrue(Files.size(path) < 2048)
        }
        val before = Files.readAllBytes(path)
        files.partialBytes = 13
        files.failNext(FaultyFiles.Step.WRITE, "ENOSPC")
        files.failNext(FaultyFiles.Step.DELETE)
        assertTrue(ledger.claim(edge(101)) is ClaimResult.Unavailable)
        assertEquals(13L, Files.size(path.resolveSibling("ledger.json.tmp")))
        ledger = open()
        assertEquals(listOf(3, 100), ledger.records().map { it.key.edge })
        for (n in 1..100) assertTrue(ledger.claim(edge(n)) is ClaimResult.Duplicate)
        assertArrayEquals(before, Files.readAllBytes(path))
        assertTrue(ledger.claim(edge(101)) is ClaimResult.Claimed)
        assertEquals(102, open().nextEdge("r", "trip"))
        assertTrue(ledger.claim(edge(1, "other")) is ClaimResult.Claimed)
        assertTrue(ledger.claim(edge(1).copy(key = RunKey("r", "next", 1))) is ClaimResult.Claimed)
    }

    @Test
    fun backlogAndSequenceExhaustionRefuseNewClaimsRatherThanRecycleKeys() {
        val ledger = InMemoryRunLedger((1..1024).map { edge(it) })
        assertTrue(ledger.claim(edge(1025)) is ClaimResult.Unavailable)
        assertEquals(1024, ledger.interruptUnfinished(2000))
        assertTrue(ledger.claim(edge(1025)) is ClaimResult.Claimed)
        assertTrue(ledger.claim(edge(Int.MAX_VALUE)) is ClaimResult.Claimed)
        assertEquals(Int.MAX_VALUE, ledger.nextEdge("r", "trip"))
        assertTrue(ledger.claim(edge(Int.MAX_VALUE)) is ClaimResult.Duplicate)
        assertTrue(ledger.claim(edge(Int.MIN_VALUE)) is ClaimResult.Unavailable)
    }

    @Test
    fun oneHundredParkCyclesKeepTheSameActionsHoldsAndFullDryRunReport() = runTest {
        val drive = timeline(buildString {
            appendLine("0 link up trip")
            repeat(100) { i ->
                val t = i * 9000
                appendLine("$t-${t + 3000}/1000 gear drive car")
                appendLine("$t-${t + 3000}/1000 speed 40 car")
                appendLine("${t + 4000}-${t + 8000}/1000 gear park car")
                appendLine("${t + 4000}-${t + 8000}/1000 speed 0 car")
            }
        })
        val rule = parkRule(cooldownMs = 15_000)
        val full = ReplaySession(drive, ledger = InMemoryRunLedger(retention = RunRetention.KEEP_ALL))
        val small = ReplaySession(drive, ledger = InMemoryRunLedger(retention = RunRetention(0)))
        for (s in listOf(full, small)) {
            s.install(rule)
            s.install(parkRule(id = "once", oncePerTrip = true, cooldownMs = 0))
            s.runToEnd()
        }
        assertEquals(51, small.recorder.calls.size)
        assertEquals(full.stepReports, small.stepReports)
        assertEquals(full.outcomes, small.outcomes)
        assertEquals(full.explain("once"), small.explain("once"))
        assertTrue(small.ledger.records().size <= 6)
        val report = DryRun.run(rule, drive)
        assertEquals(50, report.wouldRunCount)
        assertEquals(50, report.heldBackCount)
        assertEquals(
            full.ledger.recordsFor(rule.id).map { it.key to it.holdReason },
            report.entries.map { it.key to it.holdReason })
    }
}
