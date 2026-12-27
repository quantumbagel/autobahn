// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RunStatus
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Car session ids are unique across attaches and process restarts: `:link` numbers every attach's
 * session 1 again, and "once per trip" must not take the first trip's run for every later trip's.
 */
class SessionIdsTest {
    private val clock = ManualClock(0)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)

    private fun streaming(generation: Int) = CarLinkSnapshot.of(
        ProjectionState(
            link = LinkState.Streaming(true),
            generation = generation,
            surface = SurfaceStatus(generation, SurfacePhase.SHOWING, 1)
        ),
    )

    private fun released(generation: Int) = CarLinkSnapshot.of(
        ProjectionState(
            link = LinkState.Ended(Diagnosis(DiagnosisCode.DETACHED)), generation = generation,
            surface = SurfaceStatus(generation, SurfacePhase.RELEASED, 2),
        ),
    )

    @Test
    fun everyAttachGetsItsOwnIdThoughItsGenerationIsOneAgain() {
        // One counter that outlives each attach's bridge, as the app's persisted one does.
        var n = 0L
        val ids = SessionIds.of({ ++n })
        val first = CarLinkBridge({ monitor }, clock, ids = ids)
        first.onState(streaming(1))
        val a = first.current!!.sessionId
        first.onState(released(1))
        val second = CarLinkBridge({ monitor }, clock, ids = ids)
        second.onState(streaming(1))
        val b = second.current!!.sessionId
        assertNotEquals(a, b)
        assertTrue(a, a.startsWith("car-1-") && a.endsWith("-g1"))
        assertTrue(b, b.startsWith("car-2-") && b.endsWith("-g1"))
    }

    @Test
    fun aRestartedProcessWhoseCounterWasLostStillMintsANewId() {
        // The counter's last write lost with the process: the same number comes again, the random tag differs.
        val before = SessionIds.of({ 7L }).mint(1, simulated = false)
        val after = SessionIds.of({ 7L }).mint(1, simulated = false)
        assertNotEquals(before, after)
        assertTrue(SessionIds.of({ 1L }).mint(3, simulated = true).startsWith("bench-1-"))
        assertEquals(12, SessionIds.randomTag().length)
    }

    @Test
    fun aOncePerTripRuleRunsOnceOnEachOfTwoTrips() = runBlocking {
        var n = 0L
        val ids = SessionIds.of({ ++n })
        val executor = RecordingActionExecutor()
        val ledger = InMemoryRunLedger()
        val engine = AutomationEngine(SignalRegistry.standard(), monitor, ledger, executor, clock)
        val rule = AutomationRule(
            id = "on-park",
            name = "Weekend when I park",
            trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec("switch_screen", mapOf("name" to "Weekend"))),
            limits = Limits(cooldownMs = 1_000, oncePerTrip = true),
        )
        engine.propose(rule)
        engine.approve(rule.id, rule.fingerprint)

        suspend fun trip() {
            // A new attach: a new bridge and link (`:link` generation 1 again), as after the service stopped.
            val bridge = CarLinkBridge({ monitor }, clock, ids = ids)
            bridge.onState(streaming(1))
            repeat(8) {
                clock.advance(250)
                bridge.onSensors(
                    SensorBatch(speedE3 = listOf(10_000), gear = listOf(SensorBatch.GEAR_DRIVE)),
                    clock.nowMs()
                )
                engine.tick()
            }
            repeat(12) {
                clock.advance(250)
                bridge.onSensors(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
                engine.tick()
            }
            bridge.onState(released(1))
            engine.tick()
            clock.advance(60_000)
        }

        trip()
        assertEquals(1, executor.calls.size)
        trip()
        assertEquals("the second trip runs too, not held back as 'already ran this trip'", 2, executor.calls.size)
        val runs = ledger.recordsFor("on-park")
        assertEquals(listOf(RunStatus.EXECUTED, RunStatus.EXECUTED), runs.map { it.status })
        assertNotEquals(runs[0].key.sessionId, runs[1].key.sessionId)
    }
}
