// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.drive

import dev.quantumbagel.autobahn.assistant.bridge.ScreenEditorActionExecutor
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.carlink.CarCoordinator
import dev.quantumbagel.autobahn.carlink.CarLinkBridge
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import dev.quantumbagel.autobahn.clock.ClockFormat
import dev.quantumbagel.autobahn.clock.ClockService
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.talk.TalkRig
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.automation.sentence
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/**
 * Audit item 15: each periodic loop runs only while its condition holds, the first event after the condition becomes
 * true is not delayed, and the driving decision is still refreshed at least every 0.5 s while a car link is up.
 */
class TickerGatingTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val clock = ManualClock(10_000)

    /** [ms] of virtual time, with the vehicle clock kept in step. */
    private fun TestScope.pass(ms: Long, vehicle: ManualClock = clock) {
        repeat((ms / 50).toInt()) {
            vehicle.advance(50)
            advanceTimeBy(50)
            runCurrent()
        }
    }

    @Test
    fun theVehicleFeedTicksOnlyWhileATileWatchesAndACarSessionExists() = runTest {
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock)
        val feed = VehicleFeed(monitor, MutableStateFlow(false))
        feed.start(backgroundScope)
        runCurrent()
        val seen = ArrayList<VehicleFrame>()
        val watching = backgroundScope.launch { feed.frames.collect { seen += it } }
        runCurrent()
        assertEquals(1, seen.size)

        // A tile watches, no car session: nothing can age, nothing ticks.
        pass(10_000)
        assertEquals("ticked off-trip", 1, seen.size)

        // A session starts: published at once, then every second.
        monitor.onLink(LinkEvent.LinkUp("s1"))
        runCurrent()
        val atStart = seen.size
        assertTrue("the first frame of a session waited", atStart >= 2)
        assertTrue(seen.last().view.decision !is DrivingDecision.OffTrip)
        pass(3_000)
        assertEquals(atStart + 3, seen.size)

        // Nobody watches: no tick, although the session goes on.
        watching.cancel()
        runCurrent()
        val idle = feed.frames.value
        pass(10_000)
        assertSame("ticked with nobody watching", idle, feed.frames.value)

        // Watched again: a fresh frame at once, without waiting for the next second.
        val again = ArrayList<VehicleFrame>()
        backgroundScope.launch { feed.frames.collect { again += it } }
        clock.advance(10)
        runCurrent()
        assertTrue(again.last().view.atMs > idle.view.atMs)

        // The session ends: the decision change is published, then nothing ticks.
        monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        runCurrent()
        val ended = again.size
        assertEquals(DrivingDecision.OffTrip, again.last().view.decision)
        pass(10_000)
        assertEquals(ended, again.size)
    }

    @Test
    fun theClockTicksOnlyWhileItIsWatched() = runTest {
        var formats = 0
        val clock = ClockService(Clock { testScheduler.currentTime }) {
            formats++
            ClockFormat(true, Locale.UK, ZoneId.of("UTC"))
        }
        clock.start(backgroundScope)
        runCurrent()
        val built = formats
        advanceTimeBy(10 * 60_000)
        runCurrent()
        assertEquals("ticked with no clock drawn", built, formats)

        val watching = backgroundScope.launch { clock.reading.collect {} }
        runCurrent()
        assertEquals("the first reading waited", built + 1, formats)
        advanceTimeBy(3 * 60_000)
        runCurrent()
        assertEquals(built + 4, formats)
        watching.cancel()
        advanceTimeBy(10 * 60_000)
        runCurrent()
        assertEquals(built + 4, formats)
    }

    @Test
    fun theAutomationEngineIsSteppedOnlyInACarSessionWithAnActiveRuleAndAtOnceWhenOneStarts() = runTest {
        val r = TalkRig(this, temp.root.toPath(), tickMs = 250)
        r.home.controller.start()
        r.host.start()
        runCurrent()
        r.home.send(
            EditIntent.SaveAs("Weekend"),
            EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty),
            EditIntent.SaveAs("Work"),
        )
        runCurrent()
        val rule = AutomationRule(
            id = "on-park", name = "Weekend when I park", trigger = Trigger.BecameParked(),
            actions = listOf(ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"))),
            limits = Limits(cooldownMs = 0),
        )
        r.host.engine.propose(rule)
        r.host.engine.approve(rule.id, rule.fingerprint)
        val monitor = r.home.localMonitor

        // An approved rule but no car: not stepped at all.
        pass(10 * 60_000, r.home.vehicleClock)
        assertEquals(0L, r.host.engineTicks)

        // A session: the first step at once, then every 250 ms.
        monitor.onLink(LinkEvent.LinkUp("s1"))
        runCurrent()
        assertEquals(1L, r.host.engineTicks)
        pass(1_000, r.home.vehicleClock)
        assertEquals(5L, r.host.engineTicks)

        // The only rule paused: no steps; resumed: within one tick.
        r.host.engine.pause(rule.id)
        pass(250, r.home.vehicleClock)
        val paused = r.host.engineTicks
        pass(5_000, r.home.vehicleClock)
        assertEquals(paused, r.host.engineTicks)
        r.host.engine.resume(rule.id)
        pass(250, r.home.vehicleClock)
        assertEquals(paused + 1, r.host.engineTicks)

        // The session released: no steps until the next one.
        monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        runCurrent()
        val ended = r.host.engineTicks
        pass(10 * 60_000, r.home.vehicleClock)
        assertEquals(ended, r.host.engineTicks)
    }

    /** A rule about the time or the light needs looks without a car: few, only while one is on, and it then runs. */
    @Test
    fun withoutACarTheEngineLooksOnlyWhileARuleNeedsNoCar() = runTest {
        val r = TalkRig(this, temp.root.toPath()).ready()
        r.home.send(EditIntent.SaveAs("Weekend"), EditIntent.SaveAs("Work"))
        runCurrent()
        val engine = r.host.engine
        val rule = AutomationRule(
            id = "evening", name = "Weekend in the evening", trigger = Trigger.TimeOfDay(18 * 60),
            actions = listOf(
                ActionSpec(ScreenEditorActionExecutor.SWITCH_SCREEN, mapOf("name" to "Weekend"), Allowance.ANY_STATE),
            ),
        )
        engine.propose(rule)
        pass(60_000, r.home.vehicleClock)
        assertEquals("not approved, not watched", 0L, engine.history(rule.id).size.toLong())

        r.localTime = LocalDateTime.of(2026, 12, 24, 17, 59)
        engine.approve(rule.id, rule.fingerprint)
        runCurrent()
        r.localTime = LocalDateTime.of(2026, 12, 24, 18, 0)
        pass(20_000, r.home.vehicleClock)
        assertEquals("Weekend", r.home.state.document!!.activeScreen)
        assertEquals("Ran at 18:00.", engine.history(rule.id).single().sentence)

        engine.pause(rule.id)
        r.localTime = LocalDateTime.of(2026, 12, 25, 17, 59)
        pass(20_000, r.home.vehicleClock)
        r.localTime = LocalDateTime.of(2026, 12, 25, 18, 0)
        pass(20_000, r.home.vehicleClock)
        assertEquals(1, engine.history(rule.id).size)
    }

    /**
     * The safety property the gating must keep: a held Park that lapses purely by time (the car goes silent) is
     * published within 0.5 s of the moment a fresh look says so, by the car link's own refresh, with no tile drawn,
     * no automation rule and the vehicle feed gated off.
     */
    @Test
    fun aParkThatLapsesByTimeIsStillPublishedWithinHalfASecondWhileTheLinkIsUp() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val projection = MutableStateFlow(ProjectionState())
        val sensors = MutableSharedFlow<TimedSensorBatch>(extraBufferCapacity = 8)
        val heard = MutableStateFlow<Long?>(null)
        CarCoordinator(
            scope = backgroundScope,
            sources = MutableStateFlow(CarSource("test", projection, sensors, heard, simulated = false)),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            preferences = CarPreferences(InMemoryCarPreferenceStore()),
            home = f.controller.state,
            send = f.controller::onIntent,
        ).start()
        VehicleFeed(f.localMonitor, MutableStateFlow(false)).start(backgroundScope)
        f.vehicleClock.set(10_000)
        projection.value = ProjectionState(
            link = LinkState.Streaming(true),
            generation = 1,
            surface = SurfaceStatus(1, SurfacePhase.SHOWING, 1),
        )
        runCurrent()
        sensors.emit(TimedSensorBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), 10_000))
        repeat(30) {
            pass(100, f.vehicleClock)
            heard.value = f.vehicleClock.nowMs()
        }
        assertTrue("${f.localMonitor.decision.value}", f.localMonitor.decision.value is DrivingDecision.VerifiedPark)

        // The car goes silent: the hold ends by time alone.
        var lapsedAt: Long? = null
        repeat(200) {
            pass(50, f.vehicleClock)
            val now = f.vehicleClock.nowMs()
            if (lapsedAt == null && f.localMonitor.view().decision.restricted) lapsedAt = now
            val since = lapsedAt?.let { now - it }
            if (since != null && since >= 500) {
                assertTrue("published ${since} ms after the lapse: ${f.localMonitor.decision.value}",
                    f.localMonitor.decision.value.restricted)
            }
        }
        assertNotNull("the hold never lapsed", lapsedAt)
    }
}
