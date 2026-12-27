// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/**
 * The ledger's size: a ledger with 10 000 records (years of driving) is rewritten for every state change of a run
 * (claim, begin, finish). Measured with counting I/O: bytes written per transition.
 */
class LedgerSizeTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** 10 000 finished runs of 20 rules over 2 000 car sessions, in the existing file format. */
    private fun bigLedger(): Path {
        val path = folder.root.toPath().resolve("ledger.json")
        val records = (0 until 10_000).map { i ->
            RunRecord(
                RunKey("rule-${i % 20}", "car-${i / 5}-0a1b2c3d4e5f-g1", i % 5 + 1), 1, 1_000L * i,
                if (i % 3 == 0) RunStatus.HELD_BACK else RunStatus.EXECUTED, why = "verified Park after driving",
                holdReason = if (i % 3 == 0) HoldReason.CONDITION_FALSE else null,
                finishedAtMs = 1_000L * i + 200, actionResults = listOf("switch_screen: done"),
            )
        }
        val json = Json { encodeDefaults = true; prettyPrint = true }
        val body = json.encodeToString(ListSerializer(RunRecord.serializer()), records)
        Files.write(path, "{\n    \"schemaVersion\": 1,\n    \"records\": $body\n}".toByteArray())
        return path
    }

    private fun bytesPerTransition(path: Path, retention: RunRetention): Long {
        val files = FaultyFiles()
        val ledger = FileRunLedger.open(path, ManualClock(20_000_000), files, retention).ledger
        val key = RunKey("rule-1", "car-9999-ffffffffffff-g1", 1)
        ledger.claim(RunRecord(key, 1, 20_000_000, RunStatus.CLAIMED, why = "edge"))
        ledger.begin(key)
        ledger.finish(key, RunStatus.EXECUTED, 20_000_100)
        assertEquals(3, files.writes)
        return files.bytesWritten / files.writes
    }

    @Test
    fun aTransitionWritesABoundedFileWhateverTheHistory() {
        val unbounded = bytesPerTransition(bigLedger(), RunRetention.KEEP_ALL)
        val path = bigLedger()
        val before = Files.size(path)
        val bounded = bytesPerTransition(path, RunRetention.DEFAULT)
        println(
            "ledger with 10000 records ($before bytes): $unbounded bytes written per transition keeping everything, " +
                "$bounded with retention; the file is now ${Files.size(path)} bytes",
        )
        assertTrue("$bounded bytes per transition", bounded < 64 * 1024)
        assertTrue(Files.size(path) < 64 * 1024)
        // The compacted file still has what decisions need: every rule's latest run.
        val reopened = (FileRunLedger.open(path, ManualClock(0)) as LedgerOpen.Opened).ledger
        assertEquals((0 until 20).map { "rule-$it" }.toSet(), reopened.records().map { it.key.ruleId }.toSet())
        assertEquals(RunStatus.EXECUTED, reopened.recordsFor("rule-1").last().status)
    }
}
