// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/**
 * An unreadable run ledger. It is kept (never deleted), the loss is recorded and surfaced, and
 * duplicate-execution protection fails closed without blocking anything for more than one cooldown:
 * - cooldown: the loss counts as a run at the moment it was found, for every rule;
 * - once per trip and the claim key: both name the car session, which is unique per attach and process, and a lost
 *   file was written by an earlier process whose sessions are over, so nothing in it can match a session now.
 */
class LedgerRecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val garbage = "{\"schemaVersion\":1,\"records\":[{\"key\":".toByteArray()

    private fun broken(name: String = "ledger.json"): Path =
        folder.root.toPath().resolve(name).also { Files.write(it, garbage) }

    @Test
    fun anUnreadableLedgerIsKeptAsACopyAndReplacedByOneThatRemembersTheLoss() {
        val path = broken()
        val opened = FileRunLedger.open(path, ManualClock(7_000)) as LedgerOpen.Recovered
        assertEquals(path.resolveSibling("ledger.json.unreadable"), opened.keptAs)
        assertArrayEquals(garbage, Files.readAllBytes(opened.keptAs!!))
        assertTrue(opened.problem, opened.problem.contains("malformed"))
        assertEquals(7_000L, opened.ledger.historyLost!!.atMs)

        // The loss is on disk at once: a restart before any run still knows it.
        val reopened = FileRunLedger.open(path, ManualClock(9_000)) as LedgerOpen.Opened
        assertEquals(HistoryLoss(7_000, opened.problem, "ledger.json.unreadable"), reopened.ledger.historyLost)

        // A second loss keeps the first copy and adds another.
        Files.write(path, "second".toByteArray())
        val again = FileRunLedger.open(path, ManualClock(12_000)) as LedgerOpen.Recovered
        assertEquals(path.resolveSibling("ledger.json.unreadable-2"), again.keptAs)
        assertArrayEquals(garbage, Files.readAllBytes(path.resolveSibling("ledger.json.unreadable")))
        assertEquals("second", String(Files.readAllBytes(again.keptAs!!)))
    }

    @Test
    fun afterALostLedgerARuleWaitsOneCooldownAndNoLonger() = runTest {
        // The loss is found at 0 ms; the first park settles at about 10 s.
        val held =
            ReplaySession(fixture("park-drive-park"), ledger = FileRunLedger.open(broken(), ManualClock(0)).ledger)
        held.install(parkRule(cooldownMs = 60_000))
        held.runTo("first-park-settled")
        assertEquals("a run the lost file held may be seconds old", 0, held.recorder.calls.size)
        held.explain("on-park").assertHas<Reason.CooldownActive>()

        val short = ReplaySession(
            fixture("park-drive-park"),
            ledger = FileRunLedger.open(broken("short.json"), ManualClock(0)).ledger,
        )
        short.install(parkRule(cooldownMs = 5_000, oncePerTrip = true))
        short.runTo("first-park-settled")
        assertEquals(
            "one cooldown after the loss, it runs; once per trip is not held by it",
            1,
            short.recorder.calls.size
        )
    }

    @Test
    fun aLedgerThatCannotBeReadStaysInPlaceAndAMemoryLedgerStillFailsClosed() = runTest {
        val path = broken()
        val files = FaultyFiles().apply { breakStep(FaultyFiles.Step.READ, "open failed: EACCES (Permission denied)") }
        val opened = FileRunLedger.open(path, ManualClock(0), files) as LedgerOpen.Recovered
        assertNull(opened.keptAs)
        assertTrue(opened.ledger is InMemoryRunLedger)
        assertNotNull(opened.ledger.historyLost)
        assertArrayEquals("left exactly as it was", garbage, Files.readAllBytes(path))

        val s = ReplaySession(fixture("park-drive-park"), ledger = opened.ledger)
        s.install(parkRule(cooldownMs = 60_000))
        s.runTo("first-park-settled")
        assertEquals(0, s.recorder.calls.size)
        assertTrue(s.stepReports.flatMap { it.edges }.single() is EdgeOutcome.LedgerUnavailable)
        val zero = ReplaySession(fixture("park-drive-park"), ledger = opened.ledger)
        zero.install(parkRule(cooldownMs = 0))
        zero.runToEnd()
        assertEquals(0, zero.recorder.calls.size)
        assertArrayEquals("runs in memory never touch the file", garbage, Files.readAllBytes(path))
    }

    private val key = RunKey("on-park", "previous", 1)
    private val claim = RunRecord(key, 1, 0, RunStatus.CLAIMED, "edge")

    @Test
    fun invalidBytesDuplicateKeysAndTruncationAreQuarantinedWithoutSalvagingAPrefix() {
        val row =
            """{"key":{"ruleId":"r","sessionId":"s","edge":1},"ruleRevision":1,"claimedAtMs":0,"status":"CLAIMED","why":"private marker"}"""

        fun file(rows: String) = """{"schemaVersion":1,"records":[$rows]}""".toByteArray()
        val invalidUtf8 = file(row).also { it[it.indexOf('p'.code.toByte())] = 0xff.toByte() }
        val truncated = file(row).let { it.copyOf(it.size - 1) }
        listOf(invalidUtf8, file("$row,$row"), truncated, byteArrayOf()).forEachIndexed { i, bytes ->
            val path = folder.root.toPath().resolve("bad-$i.json")
            Files.write(path, bytes)
            val recovered = FileRunLedger.open(path, ManualClock(50)) as LedgerOpen.Recovered
            assertArrayEquals(bytes, Files.readAllBytes(recovered.keptAs!!))
            assertTrue(recovered.ledger.records().isEmpty())
            assertTrue("private marker" !in recovered.problem)
            assertEquals(50L, FileRunLedger.open(path, ManualClock(60)).ledger.historyLost!!.atMs)
        }
    }

    @Test
    fun oversizedLedgerIsNotCopiedOrOverwritten() {
        val path = folder.newFile("oversize.json").toPath()
        val length = 8L * 1024 * 1024 + 1
        java.io.RandomAccessFile(path.toFile(), "rw").use { it.setLength(length) }
        val recovered = FileRunLedger.open(path, ManualClock()) as LedgerOpen.Recovered
        assertNull(recovered.keptAs)
        assertTrue(recovered.ledger.claim(claim) is ClaimResult.Unavailable)
        assertEquals(length, Files.size(path))
    }

    @Test
    fun failedInterruptionCannotResurrectAPendingActionWhenStorageRecovers() {
        val path = folder.root.toPath().resolve("ledger.json")
        val files = FaultyFiles()
        val ledger = FileRunLedger.open(path, ManualClock(), files).ledger
        assertTrue(ledger.claim(claim) is ClaimResult.Claimed)
        files.failNext(FaultyFiles.Step.FSYNC)
        assertEquals(0, ledger.interruptUnfinished(10))
        assertTrue(ledger.begin(key) is TransitionResult.Unavailable)
        assertTrue(ledger.claim(claim.copy(key = key.copy(edge = 2))) is ClaimResult.Unavailable)
        assertEquals(1, ledger.interruptUnfinished(20))
        assertTrue(ledger.begin(key) is TransitionResult.WrongState)
    }

    @Test
    fun lostFinishAfterExecutionCountsAcrossRestartAndCannotRepeatInsideCooldown() = runTest {
        val path = folder.root.toPath().resolve("ledger.json")
        val files = FaultyFiles()
        val ledger = FileRunLedger.open(path, ManualClock(), files).ledger
        ledger.claim(claim)
        ledger.begin(key)
        files.partialBytes = 7
        files.failNext(FaultyFiles.Step.WRITE)
        assertTrue(ledger.finish(key, RunStatus.EXECUTED, 10) is TransitionResult.Unavailable)
        val reopened = FileRunLedger.open(path, ManualClock()).ledger
        assertEquals(RunStatus.EXECUTING, reopened.get(key)!!.status)
        val s = ReplaySession(fixture("park-drive-park"), ledger = reopened)
        s.install(parkRule(cooldownMs = 60_000))
        s.runToEnd()
        assertEquals(0, s.recorder.calls.size)
        assertEquals(HoldReason.COOLDOWN, reopened.records().last().holdReason)
        assertTrue(reopened.claim(claim) is ClaimResult.Duplicate)
        assertEquals(RunStatus.FAILED, FileRunLedger.open(path, ManualClock()).ledger.get(key)!!.status)
    }

    @Test
    fun aCrashOrFailureWhileRecoveringLeavesTheOriginalToBeFoundAgain() {
        val path = broken()
        val files = FaultyFiles()
        // The copy is written; replacing the ledger fails (a full disk, or the process dying at that moment).
        files.failNth(FaultyFiles.Step.RENAME, 2)
        val first = FileRunLedger.open(path, ManualClock(0), files) as LedgerOpen.Recovered
        assertNull(first.keptAs)
        assertTrue(first.problem, first.problem.contains("could not be set aside"))
        assertArrayEquals(garbage, Files.readAllBytes(path))

        val second = FileRunLedger.open(path, ManualClock(5_000)) as LedgerOpen.Recovered
        assertNotNull(second.keptAs)
        assertArrayEquals(garbage, Files.readAllBytes(second.keptAs!!))
        assertEquals(
            5_000L,
            (FileRunLedger.open(path, ManualClock(6_000)) as LedgerOpen.Opened).ledger.historyLost!!.atMs
        )
    }
}
