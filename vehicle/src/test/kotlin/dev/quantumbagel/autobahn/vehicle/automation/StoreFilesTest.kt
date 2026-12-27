// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/**
 * The automation stores' file I/O: one seam ([StoreFiles]) whose system implementation uses only calls Android 10
 * (API 29) has, so the ledger no longer calls `Files.readString`/`writeString` (API 36.1 on Android). Every write goes
 * to a temporary file, is forced to storage, then renamed over the original.
 */
class StoreFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun fixture(name: String, into: Path): Path {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/automation/$name")) { "no fixture $name" }
            .use { it.readBytes() }
        Files.createDirectories(into.parent)
        Files.write(into, bytes)
        return into
    }

    private fun open(path: Path, files: StoreFiles = StoreFiles.SYSTEM) =
        (FileRunLedger.open(path, ManualClock(0), files) as LedgerOpen.Opened).ledger

    @Test
    fun theLedgerReadsAndWritesThroughTheSeamAndForcesEachWriteBeforeTheRename() {
        val dir = folder.newFolder("seam").toPath()
        val path = dir.resolve("ledger.json")
        val files = FaultyFiles()
        val ledger = open(path, files)
        val key = RunKey("r", "s1", 1)
        assertTrue(ledger.claim(RunRecord(key, 1, 100, RunStatus.CLAIMED, why = "edge")) is ClaimResult.Claimed)
        assertEquals(listOf("write ledger.json.tmp", "rename ledger.json.tmp ledger.json"), files.log)
        assertEquals(listOf("ledger.json"), Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() })

        val again = FaultyFiles()
        val reopened = open(path, again)
        assertEquals(listOf("read ledger.json"), again.log)
        assertEquals(ledger.records(), reopened.records())
    }

    @Test
    fun aLedgerInTheExistingFormatLoadsAndKeepsLoadingAfterTheFirstWrite() {
        val path = fixture("ledger-v1.json", folder.root.toPath().resolve("automations/ledger.json"))
        val ledger = open(path)
        val records = ledger.records()
        assertEquals(4, records.size)
        assertEquals(
            listOf(RunStatus.EXECUTED, RunStatus.HELD_BACK, RunStatus.EXECUTED_REDUCED, RunStatus.EXECUTING),
            records.map { it.status },
        )
        assertEquals(HoldReason.COOLDOWN, records[1].holdReason)
        assertEquals(listOf("switch_screen: done"), records[0].actionResults)
        assertEquals("open_app: Maps was placed as a shortcut", records[2].detail)
        assertEquals(3, ledger.nextEdge("on-park", "car-7-0a1b2c3d4e5f-g1"))

        // The process that left the EXECUTING record is gone: it is interrupted, written, and read back.
        assertEquals(1, ledger.interruptUnfinished(1_000_000))
        val reopened = open(path)
        assertEquals(ledger.records(), reopened.records())
        assertEquals(HoldReason.INTERRUPTED, reopened.records().last().holdReason)
        assertTrue(String(Files.readAllBytes(path), Charsets.UTF_8).contains("\"schemaVersion\": 1"))
    }

    @Test
    fun aFailedRenameLeavesTheFileAsItWasAndNoTemporaryFile() {
        val dir = folder.newFolder("rename").toPath()
        val path = dir.resolve("ledger.json")
        val ledger = open(path)
        ledger.claim(RunRecord(RunKey("r", "s1", 1), 1, 100, RunStatus.CLAIMED, why = "edge"))
        val before = Files.readAllBytes(path)

        val files = FaultyFiles()
        val failing = open(path, files)
        files.failNext(FaultyFiles.Step.RENAME)
        val result = failing.claim(RunRecord(RunKey("r", "s1", 2), 1, 200, RunStatus.CLAIMED, why = "edge"))
        assertTrue(result is ClaimResult.Unavailable)
        assertArrayEquals(before, Files.readAllBytes(path))
        assertFalse(Files.exists(dir.resolve("ledger.json.tmp")))
        assertEquals(1, failing.records().size)
    }

    @Test
    fun theSystemFilesReplaceAFileAtomicallyAndReadItBack() {
        val path = folder.root.toPath().resolve("a/b/c.json")
        StoreFiles.SYSTEM.replace(path, "one".toByteArray())
        StoreFiles.SYSTEM.replace(path, "two".toByteArray())
        assertEquals("two", String(StoreFiles.SYSTEM.read(path), Charsets.UTF_8))
        assertFalse(Files.exists(path.resolveSibling("c.json.tmp")))
    }
}
