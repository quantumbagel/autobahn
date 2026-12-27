// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay


import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.policy.ParkBasis
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry

import dev.quantumbagel.autobahn.vehicle.signals.SignalStore

import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import dev.quantumbagel.autobahn.vehicle.timeline
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Replaying into a runtime the caller built, on the caller's clock, under the caller's control. */
class TimelinePlayerTest {
    private val registry = SignalRegistry.standard()

    /** A runtime the "app" owns: its own clock (already running), store, monitor, engine, ledger and executor. */
    private class Runtime(registry: SignalRegistry, startMs: Long) {
        val clock = ManualClock(startMs)
        val store = SignalStore(registry, clock)
        val monitor = DrivingMonitor(store, clock)
        val executor = RecordingActionExecutor()
        val ledger = InMemoryRunLedger()
        val engine = AutomationEngine(registry, monitor, ledger, executor, clock)

        fun install(rule: AutomationRule) {
            engine.propose(rule)
            assertTrue(engine.approve(rule.id, engine.preview(rule.id)!!.fingerprint) is RuleChange.Changed)
        }
    }

    @Test
    fun theCallersOwnObjectsAreDrivenAndNothingElseIsCreated() = runTest {
        val rt = Runtime(registry, startMs = 50_000)
        rt.install(parkRule())
        val player = TimelinePlayer(fixture("acceptance-drive-light-gap-park"), rt.clock, rt.monitor, rt.engine)
        assertSame(rt.monitor, player.monitor)
        assertSame(rt.engine, player.engine)
        assertEquals(50_000L, player.originMs)

        player.runTo("gap")
        assertEquals(50_000L + 23_000, rt.clock.nowMs())
        assertEquals(23_000L, player.offsetMs)
        assertEquals(LinkState.Connected("s1"), rt.monitor.linkState)
        assertEquals(0, rt.executor.calls.size)

        player.runTo("fired")
        assertEquals(1, rt.executor.calls.size)
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), rt.monitor.decision.value)
        assertEquals(1, rt.ledger.records().size)

        player.runToEnd()
        assertTrue(player.isFinished)
        assertEquals("repeated Park samples do not run it again", 1, rt.executor.calls.size)
        // Samples are stamped on the caller's clock, offset by where it was when the player was made.
        assertEquals(50_000L + 30_000, rt.store.snapshot().reading(Signals.GEAR).observedAtMs)
    }

    @Test
    fun theSameDriveGivesTheSameResultsAsAFreshReplaySession() = runTest {
        val rt = Runtime(registry, startMs = 7_000)
        rt.install(parkRule(cooldownMs = 5_000))
        TimelinePlayer(fixture("park-drive-park"), rt.clock, rt.monitor, rt.engine).runToEnd()

        val fresh = ReplaySession(fixture("park-drive-park"))
        fresh.engine.propose(parkRule(cooldownMs = 5_000))
        fresh.engine.approve("on-park", fresh.engine.preview("on-park")!!.fingerprint)
        fresh.runToEnd()

        assertEquals(2, rt.ledger.records().size)
        assertEquals(fresh.ledger.records().map { it.key }, rt.ledger.records().map { it.key })
        assertEquals(fresh.ledger.records().map { it.status }, rt.ledger.records().map { it.status })
        assertEquals(fresh.monitor.decision.value, rt.monitor.decision.value)
    }

    @Test
    fun theCallerSteersTimeInSmallStepsAndCanStepByHand() = runTest {
        val rt = Runtime(registry, startMs = 0)
        val player = TimelinePlayer(
            fixture("moving-between-trigger-and-execution"),
            rt.clock,
            rt.monitor,
            rt.engine,
            autoExecute = false
        )
        rt.install(parkRule())

        // A real-time loop: 250 ms at a time.
        var at = 0L
        while (at < 5_000) {
            at += 250
            player.advanceTo(at)
        }
        assertEquals(1, player.pending.size)
        assertEquals("nothing runs until the caller says so", 0, rt.executor.calls.size)

        player.advanceBy(100)
        assertEquals(5_100L, player.offsetMs)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rt.monitor.decision.value)
        val outcomes = player.executePending()
        assertEquals(0, rt.executor.calls.size)
        assertEquals(1, outcomes.size)
        assertEquals(emptyList<Any>(), player.pending)

        // A manual step at the current time returns the engine's report.
        assertEquals(5_100L, player.step()!!.atMs)
    }

    @Test
    fun withNoEngineItJustFeedsTheMonitor() = runTest {
        val rt = Runtime(registry, startMs = 0)
        val player = TimelinePlayer(fixture("acceptance-drive-light-gap-park"), rt.clock, rt.monitor)
        player.runTo("driving")
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rt.monitor.decision.value)
        assertNull(player.step())
        player.runTo("gap")
        assertTrue("staleness is noticed even without an engine", rt.monitor.decision.value is DrivingDecision.Unknown)
        assertEquals(emptyList<Any>(), player.executePending())
    }

    @Test
    fun aRestartAsksTheCallerForAFreshRuntime() = runTest {
        val first = Runtime(registry, startMs = 0)
        first.install(parkRule(cooldownMs = 5_000))
        val player = TimelinePlayer(fixture("restart-after-edge"), first.clock, first.monitor, first.engine) {
            // The app rebuilds store, monitor and engine on the same clock, ledger and executor, keeping the approved rules.
            val monitor = DrivingMonitor(SignalStore(registry, first.clock), first.clock)
            PlayerRuntime(
                monitor,
                AutomationEngine(registry, monitor, first.ledger, first.executor, first.clock, first.engine.rules())
            )
        }
        player.runTo("fired")
        assertEquals(1, first.executor.calls.size)
        val before = player.engine
        player.runTo("repeated")
        assertTrue("the player carries on with the new runtime", before !== player.engine)
        assertEquals(1, first.executor.calls.size)
        player.runTo("second-edge")
        assertEquals(2, first.executor.calls.size)
        assertEquals(0, player.skippedRestarts)
    }

    @Test
    fun withoutARestartHandlerTheRestartIsSkippedAndCounted() = runTest {
        val rt = Runtime(registry, startMs = 0)
        rt.install(parkRule(cooldownMs = 5_000))
        val player = TimelinePlayer(fixture("restart-after-edge"), rt.clock, rt.monitor, rt.engine)
        val engine = player.engine
        player.runToEnd()
        assertSame(engine, player.engine)
        assertEquals(1, player.skippedRestarts)
    }

    @Test
    fun replayingBackwardsPastAnUnknownMarkOrWithoutATickIsRefused() = runTest {
        val rt = Runtime(registry, startMs = 0)
        val player = TimelinePlayer(fixture("acceptance-drive-light-gap-park"), rt.clock, rt.monitor, rt.engine)
        player.advanceTo(5_000)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { player.advanceTo(1_000) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { player.runTo("nope") } }
        assertThrows(IllegalArgumentException::class.java) {
            TimelinePlayer(timeline("0 mark a"), rt.clock, rt.monitor, tickMs = 0)
        }
    }

    @Test
    fun theClockMayBeSharedWithOtherComponentsThatAlsoMoveIt() = runTest {
        val rt = Runtime(registry, startMs = 0)
        val player = TimelinePlayer(fixture("connect-while-parked"), rt.clock, rt.monitor, rt.engine)
        player.advanceTo(3_000)
        rt.clock.advance(100) // someone else moved the shared clock
        assertEquals(3_100L, player.offsetMs)
        player.advanceTo(10_000)
        assertEquals(10_000L, player.offsetMs)
    }

    @Test
    fun aClockThatRunsByItselfIsDrivenWithPumpAndNeverMoved() = runTest {
        // The app's live objects: a clock nobody can set, already running.
        var now = 500_000L
        val clock = VehicleClock { now }
        val store = SignalStore(registry, clock)
        val monitor = DrivingMonitor(store, clock)
        val player = TimelinePlayer(fixture("acceptance-drive-light-gap-park"), clock, monitor)
        assertEquals(500_000L, player.originMs)

        player.pump()
        assertEquals(LinkState.Connected("s1"), monitor.linkState)
        assertEquals(1, store.snapshot().readings(Signals.GEAR).size)

        now += 6_000
        player.pump()
        assertEquals(6_000L, player.offsetMs)
        assertEquals(500_000L + 6_000, now)
        assertTrue(monitor.decision.value.restricted || monitor.decision.value is DrivingDecision.VerifiedPark)

        assertThrows(IllegalStateException::class.java) { runBlocking { player.advanceTo(10_000) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { player.runToEnd() } }
    }

    @Test
    fun pumpAppliesEverythingDueAndOnlyOnce() = runTest {
        val rt = Runtime(registry, startMs = 0)
        val text = "0 link up s1\n0 gear park car\n1000 speed 30 car\n3000 speed 0 car"
        val player = TimelinePlayer(timeline(text), rt.clock, rt.monitor)
        player.pump()
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), rt.monitor.decision.value)
        rt.clock.set(1_500)
        player.pump()
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rt.monitor.decision.value)
        rt.clock.set(10_000)
        player.pump()
        assertTrue(player.isFinished)
        player.pump()
        assertEquals(1, rt.store.snapshot().readings(Signals.GEAR).size)
    }
}
