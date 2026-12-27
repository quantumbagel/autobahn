// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/**
 * Question 13 in DECISIONS.md: run records are stamped on `elapsedRealtime`, which starts again at every
 * boot. Records now also carry the boot and the wall clock, and [Cooldown] decides across boots.
 */
class CooldownAcrossBootsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val minute = 60_000L
    private val hour = 3_600_000L
    private val then = 1_800_000_000_000L // wall clock at the run, epoch ms (synthetic)

    private fun boot(id: String?, wall: Long?) = BootClock(id, bootStartMs = 0) { wall }

    private fun remaining(atMs: Long, bootId: String?, wallMs: Long?, nowMs: Long, now: BootClock) =
        Cooldown.remaining(atMs, bootId, wallMs, minute, nowMs, now)

    @Test
    fun sameBootUsesTheMonotonicClockOnly() {
        // The wall clock moved by a day meanwhile: within one boot it is ignored.
        val now = boot("b1", then + 24 * hour)
        assertEquals(30_000L, remaining(100_000, "b1", then, 130_000, now))
        assertEquals(0L, remaining(100_000, "b1", then, 160_000, now))
    }

    @Test
    fun rebootWithTheClockUnchangedCountsTheTimeTheDeviceWasOff() {
        // Ran at uptime 1 h; rebooted; 50 s of wall time later this boot is 20 s up.
        assertEquals(10_000L, remaining(hour, "b1", then, 20_000, boot("b2", then + 50_000)))
        assertEquals(0L, remaining(hour, "b1", then, 30_000, boot("b2", then + 60_000)))
        // The old bug: when this boot's uptime passes the old stamp, nothing cools the rule down.
        assertEquals(0L, remaining(hour, "b1", then, hour + 5_000, boot("b2", then + hour + 35_000)))
    }

    @Test
    fun rebootWithTheClockSetBackHoldsAtMostOneCooldownAfterBoot() {
        val back = then - 24 * hour
        assertEquals(minute - 5_000, remaining(hour, "b1", then, 5_000, boot("b2", back + 5_000)))
        assertEquals(0L, remaining(hour, "b1", then, minute, boot("b2", back + minute)))
        assertEquals("never again later", 0L, remaining(hour, "b1", then, 10 * hour, boot("b2", back + 10 * hour)))
    }

    @Test
    fun rebootWithTheClockSetForwardBelievesTheWallClock() {
        assertEquals(0L, remaining(hour, "b1", then, 5_000, boot("b2", then + 24 * hour)))
    }

    @Test
    fun aMissingStampIsHeldAtMostOneCooldownNeverForever() {
        // An earlier boot without a wall stamp: at least this boot's uptime has passed.
        assertEquals(minute - 5_000, remaining(hour, "b1", null, 5_000, boot("b2", then)))
        assertEquals(0L, remaining(hour, "b1", null, minute, boot("b2", then)))
        // No boot id on the record: a stamp in the future is an earlier boot; one in the past may be this boot.
        assertEquals(minute - 5_000, remaining(hour, null, null, 5_000, boot("b2", then)))
        assertEquals(50_000L, remaining(20_000, null, null, 30_000, boot("b2", then)))
        // This boot's id unknown: the same reading.
        assertEquals(50_000L, remaining(20_000, "b1", then, 30_000, boot(null, then)))
    }

    @Test
    fun untrustedWallTimeCannotBypassAnUnknownOrContradictoryBoot() {
        val jumped = then + 24 * hour
        assertEquals(minute, remaining(hour, null, then, 5_000, BootClock.UNKNOWN))
        assertEquals(minute, remaining(hour, "b1", then, 5_000, boot("b1", jumped)))
        assertEquals(minute - 5_000, remaining(hour, "b1", then, 5_000, boot(null, jumped)))
        assertEquals(minute - 5_000, remaining(hour, null, then, 5_000, boot("b2", jumped)))
        assertEquals(minute - 5_000, remaining(hour, "b1", Long.MAX_VALUE, 5_000, boot("b2", Long.MIN_VALUE)))
        assertEquals(minute, remaining(hour, "b1", null, 5_000, BootClock("b2", bootStartMs = null)))
        assertEquals(0L, Cooldown.remaining(hour, null, null, 0, 5_000, BootClock.UNKNOWN))
    }

    @Test
    fun unknownAndroidBootPersistsProofOfAnEarlierRunAndLossBeforeUptimeCatchesUp() {
        val path = folder.root.toPath().resolve("ledger.json")
        Files.write(path, "broken".toByteArray())
        val old = FileRunLedger.open(path, ManualClock(hour), boot = boot("b1", then)).ledger
        val key = RunKey("r", "s", 1)
        old.claim(RunRecord(key, 1, hour, RunStatus.CLAIMED, "edge"))
        old.finish(key, RunStatus.EXECUTED, hour)
        val unknown = boot(null, then + 24 * hour)
        val early = FileRunLedger.open(path, ManualClock(5_000), boot = unknown).ledger
        assertEquals(BootClock.EARLIER_BOOT, early.get(key)!!.bootId)
        assertEquals(BootClock.EARLIER_BOOT, early.historyLost!!.bootId)
        val later = FileRunLedger.open(path, ManualClock(hour + 1), boot = unknown).ledger
        val record = later.get(key)!!
        val loss = later.historyLost!!
        assertEquals(0L, remaining(record.claimedAtMs, record.bootId, record.wallMs, hour + 1, unknown))
        assertEquals(0L, remaining(loss.atMs, loss.bootId, loss.wallMs, hour + 1, unknown))
    }

    @Test
    fun aRunFromThePreviousBootAnHourAgoDoesNotHoldTheFirstParkOfThisBoot() = runTest {
        // Ran at uptime 9.5 s in boot b1, an hour ago; this boot's first park settles at uptime ~10 s.
        val old = RunRecord(
            RunKey("on-park", "car-1-aaaaaaaaaaaa-g1", 1), 1, 9_500, RunStatus.EXECUTED, why = "edge",
            finishedAtMs = 9_600, bootId = "b1", wallMs = then,
        )
        val ledger = InMemoryRunLedger(listOf(old), boot = boot("b2", then + hour))
        val s = ReplaySession(fixture("park-drive-park"), ledger = ledger)
        s.install(parkRule(cooldownMs = minute))
        s.runTo("first-park-settled")
        assertEquals(1, s.recorder.calls.size)
        val run = ledger.recordsFor("on-park").last()
        assertEquals("b2", run.bootId)
        assertEquals(then + hour, run.wallMs)
    }

    @Test
    fun aRunFromThePreviousBootSecondsAgoStillHolds() = runTest {
        val old = RunRecord(
            RunKey("on-park", "car-1-aaaaaaaaaaaa-g1", 1), 1, hour, RunStatus.EXECUTED, why = "edge",
            finishedAtMs = hour, bootId = "b1", wallMs = then,
        )
        val s = ReplaySession(
            fixture("park-drive-park"),
            ledger = InMemoryRunLedger(listOf(old), boot = boot("b2", then + 15_000))
        )
        s.install(parkRule(cooldownMs = minute))
        s.runTo("first-park-settled")
        assertEquals("rebooted 15 s after the run, the minute is not over", 0, s.recorder.calls.size)
        s.explain("on-park").assertHas<Reason.CooldownActive>()
    }

    @Test
    fun legacyRecordsAreGivenABootOnceAndAreNotJudgedAgainLater() {
        val path = folder.root.toPath().resolve("ledger.json")
        Files.write(
            path,
            checkNotNull(javaClass.getResourceAsStream("/automation/ledger-v1.json")).use { it.readBytes() })
        // The fixture's stamps are 120 s, 150 s, 900 s and 950 s; this boot is 500 s up.
        val ledger = FileRunLedger.open(path, ManualClock(500_000), boot = boot("b9", then)).ledger
        assertEquals(
            listOf("b9", "b9", BootClock.EARLIER_BOOT, BootClock.EARLIER_BOOT),
            ledger.records().map { it.bootId })

        // The open stored the adopted ids; a later open in this boot, when uptime has passed 950 s, keeps them.
        val later = FileRunLedger.open(path, ManualClock(2_000_000), boot = boot("b9", then)).ledger
        assertEquals(
            listOf("b9", "b9", BootClock.EARLIER_BOOT, BootClock.EARLIER_BOOT),
            later.records().map { it.bootId })
        val fuel = later.recordsFor("fuel-low").last()
        assertEquals(
            "an earlier boot's run never cools a rule down once this boot is a cooldown old",
            0L,
            Cooldown.remaining(fuel.claimedAtMs, fuel.bootId, fuel.wallMs, minute, 950_500, later.boot),
        )
    }

    @Test
    fun anAdoptionThatCannotBeStoredAtOpenIsStoredByTheNextWrite() {
        val path = folder.root.toPath().resolve("ledger.json")
        Files.write(
            path,
            checkNotNull(javaClass.getResourceAsStream("/automation/ledger-v1.json")).use { it.readBytes() })
        val files = FaultyFiles().apply { failNext(FaultyFiles.Step.RENAME) }
        val opened = FileRunLedger.open(path, ManualClock(500_000), files, boot = boot("b9", then)) as LedgerOpen.Opened
        assertEquals("injected rename failure", opened.migrationPending)
        opened.ledger.interruptUnfinished(500_000)
        val later = FileRunLedger.open(path, ManualClock(2_000_000), boot = boot("b9", then)) as LedgerOpen.Opened
        assertEquals(null, later.migrationPending)
        assertEquals(BootClock.EARLIER_BOOT, later.ledger.recordsFor("fuel-low").last().bootId)
    }

    @Test
    fun aLostHistoryIsStampedWithTheBootAndHoldsAcrossARebootForOneCooldownAtMost() {
        val path = folder.root.toPath().resolve("ledger.json")
        Files.write(path, "{ broken".toByteArray())
        FileRunLedger.open(path, ManualClock(hour), boot = boot("b1", then))
        val lost = FileRunLedger.open(path, ManualClock(5_000), boot = boot("b2", then + 10_000)).ledger.historyLost!!
        assertEquals("b1", lost.bootId)
        val now = boot("b2", then + 10_000)
        assertEquals(minute - 10_000, Cooldown.remaining(lost.atMs, lost.bootId, lost.wallMs, minute, 5_000, now))
    }
}
