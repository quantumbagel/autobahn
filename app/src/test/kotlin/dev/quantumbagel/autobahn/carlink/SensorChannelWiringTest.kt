// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.SurfacePhase
import dev.quantumbagel.autobahn.car.service.SurfaceStatus
import dev.quantumbagel.autobahn.car.service.TimedSensorBatch
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.link.message.SensorBatch
import dev.quantumbagel.autobahn.link.message.SensorType
import dev.quantumbagel.autobahn.link.session.SensorChannelEvent
import dev.quantumbagel.autobahn.link.session.SensorUnavailableReason
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.ui.parkWarning
import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.CarState
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.drive.CarDataLine
import dev.quantumbagel.autobahn.drive.CarDataPresenter
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossDetail
import dev.quantumbagel.autobahn.vehicle.policy.SensorLossReason
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The head unit's sensor channel into `:vehicle`: a closed or refused channel, or a required sensor
 * that never starts, ends a held Park at once; declarations make movement observable; every time is `:car`'s receipt
 * time, so a consumer that is behind cannot lengthen a hold (review M2).
 */
class SensorChannelWiringTest {
    private val clock = ManualClock(10_000)
    private val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock, gearDelivery = inMemoryGearDelivery())

    private fun started(type: Int, at: Long = clock.nowMs()) = SensorChannelEvent.Started(type, at)

    private fun unavailable(type: Int, reason: SensorUnavailableReason, at: Long = clock.nowMs()) =
        SensorChannelEvent.Unavailable(type, reason, atMs = at)

    /** Connected, speed and gear started, Park and zero speed reported, then 5 s of link liveness only: held. */
    private fun heldPark(): CarVehicleLink {
        val link = CarVehicleLink({ monitor }, "car-x", clock)
        link.up()
        link.onSensorEvent(started(SensorType.SPEED))
        link.onSensorEvent(started(SensorType.GEAR))
        link.onBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        repeat(10) {
            clock.advance(500)
            link.alive(clock.nowMs())
        }
        val view = monitor.recheck()
        assertTrue("${view.decision}", view.decision is DrivingDecision.VerifiedPark)
        assertTrue(view.gear.held)
        return link
    }

    @Test
    fun theHeadUnitClosingItsSensorChannelEndsAHeldParkAtOnce() {
        val link = heldPark()
        link.onSensorEvent(unavailable(SensorType.SPEED, SensorUnavailableReason.CHANNEL_CLOSED))
        val view = monitor.recheck()
        assertEquals(DrivingDecision.Unknown(UnknownCause.SENSORS_LOST), view.decision)
        assertEquals(GearHoldCode.NOT_HELD_SENSORS_LOST, view.gear.hold)
        assertEquals(SensorLossReason.CHANNEL_CLOSED, view.gear.sensorsLost)
        // Liveness alone never brings it back.
        repeat(10) {
            clock.advance(500)
            link.alive(clock.nowMs())
        }
        assertTrue(monitor.recheck().decision.restricted)
    }

    @Test
    fun aRefusedOrUnansweredChannelIsALossToo() {
        val link = heldPark()
        link.onSensorEvent(unavailable(SensorType.GEAR, SensorUnavailableReason.CHANNEL_UNANSWERED))
        val g = monitor.recheck().gear
        assertEquals(SensorLossReason.CHANNEL_REFUSED, g.sensorsLost)
        assertEquals(SensorLossDetail.CHANNEL_OPEN_UNANSWERED, g.sensorsLostDetail)
        assertEquals(SensorLossDetail.CHANNEL_OPEN_UNANSWERED.sentence, g.lossSentence)
        assertEquals(
            listOf(
                CarDataLine.SensorsLost(
                    SensorLossReason.CHANNEL_REFUSED, SensorLossDetail.CHANNEL_OPEN_UNANSWERED,
                    SensorLossDetail.CHANNEL_OPEN_UNANSWERED.sentence,
                ),
            ),
            CarDataPresenter.lines(g),
        )
    }

    @Test
    fun theHeadUnitReportingAnErrorForTheGearIsALossWithItsOwnCause() {
        val link = heldPark()
        link.onSensorEvent(unavailable(SensorType.GEAR, SensorUnavailableReason.ERROR_REPORTED))
        val view = monitor.recheck()
        assertEquals(GearHoldCode.NOT_HELD_SENSORS_LOST, view.gear.hold)
        assertEquals(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED, view.gear.sensorsLostDetail)
        assertEquals(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED.sentence, view.gear.lossSentence)
        assertTrue(view.decision.restricted)
    }

    @Test
    fun theGearsStartFailingIsALossButAnUnneededSensorsIsNot() {
        val link = heldPark()
        link.onSensorEvent(unavailable(SensorType.NIGHT_MODE, SensorUnavailableReason.START_REJECTED))
        link.onSensorEvent(unavailable(SensorType.PARKING_BRAKE, SensorUnavailableReason.START_UNANSWERED))
        assertNull(monitor.recheck().gear.sensorsLost)
        assertTrue(monitor.recheck().decision is DrivingDecision.VerifiedPark)
        link.onSensorEvent(unavailable(SensorType.GEAR, SensorUnavailableReason.START_UNANSWERED))
        assertEquals(SensorLossReason.START_UNANSWERED, monitor.recheck().gear.sensorsLost)
        assertTrue(monitor.recheck().decision.restricted)
    }

    @Test
    fun losingTheLastMovementSignalEndsTheHoldLosingOneOfTwoDoesNot() {
        val link = heldPark()
        link.onSensorEvent(started(SensorType.DRIVING_STATUS))
        link.onSensorEvent(unavailable(SensorType.SPEED, SensorUnavailableReason.ERROR_REPORTED))
        val one = monitor.recheck()
        assertTrue("driving status still shows movement: ${one.decision}", one.gear.held)
        link.onSensorEvent(unavailable(SensorType.DRIVING_STATUS, SensorUnavailableReason.START_REJECTED))
        val both = monitor.recheck()
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, both.gear.hold)
        assertTrue(both.decision.restricted)
    }

    /** Safety follow-up: speed is the only movement signal (no driving status) and fails while Park is held. */
    @Test
    fun theSpeedSensorFailingMidHoldWithNoDrivingStatusRestrictsAtOnce() {
        val link = heldPark()
        assertFalse(monitor.sensorsProvided[dev.quantumbagel.autobahn.vehicle.policy.VehicleSensor.DRIVING_STATUS] == true)
        link.onSensorEvent(unavailable(SensorType.SPEED, SensorUnavailableReason.START_REJECTED))
        // No tick, no time passing: the very next evaluation is restricted.
        val view = monitor.recheck()
        assertTrue("${view.decision}", view.decision.restricted)
        assertFalse(view.gear.held)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, view.gear.hold)
        assertNull("a movement sensor failing is not a lost channel", view.gear.sensorsLost)
        val line = CarDataPresenter.lines(view.gear).first()
        assertEquals(CarDataLine.HoldEnded(GearHoldCode.NOT_HELD_MOVEMENT_LOST, view.gear.sentence), line)
        val ended = line as CarDataLine.HoldEnded
        assertTrue(ended.movementLost)
        val rule = AutomationRule("park", "On parking", Trigger.BecameParked(), actions = listOf(ActionSpec("pause_music")))
        val active = rule.approvedAs("test", 0)
        val unrelated = rule.copy(trigger = Trigger.CarConnected).approvedAs("test", 0)
        val conditional = unrelated.copy(conditions = listOf(Condition.While(CarState.PARKED))).approvedAs("test", 0)
        assertNull(parkWarning(ended, listOf(rule, active.copy(paused = true), unrelated)))
        assertEquals(R.string.car_park_automation_lost, parkWarning(ended, listOf(conditional)))

        // Speed comes back: the old Park is still not kept until the car reports its gear again.
        clock.advance(500)
        link.alive(clock.nowMs())
        link.onSensorEvent(started(SensorType.SPEED))
        val back = monitor.recheck()
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, back.gear.hold)
        assertTrue(back.decision.restricted)
        assertEquals(
            CarDataLine.HoldEnded(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, back.gear.sentence),
            CarDataPresenter.lines(back.gear).first(),
        )
        val recovered = CarDataPresenter.lines(back.gear).first() as CarDataLine.HoldEnded
        assertEquals(R.string.car_park_automation_returned, parkWarning(recovered, listOf(active)))
        link.onBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        assertTrue(monitor.recheck().decision is DrivingDecision.VerifiedPark)
    }

    @Test
    fun aDeclaredMovementSignalMakesMovementObservableBeforeAnyReading() {
        val link = CarVehicleLink({ monitor }, "car-y", clock)
        link.up()
        link.onSensorEvent(started(SensorType.DRIVING_STATUS))
        link.onSensorEvent(started(SensorType.GEAR))
        link.onBatch(SensorBatch(gear = listOf(SensorBatch.GEAR_PARK)), clock.nowMs())
        repeat(8) {
            clock.advance(500)
            link.alive(clock.nowMs())
        }
        val view = monitor.recheck()
        assertTrue(view.gear.movementObservable)
        assertTrue("${view.decision}", view.gear.held)
    }

    @Test
    fun aLossReceivedJustBeforeTheLinkWasProcessedStillAppliesAStaleOneFromAnEarlierSessionDoesNot() {
        // Received by :car at 9 000, before this link's `up` is processed at 10 000; it is this session's status.
        val early = unavailable(SensorType.SPEED, SensorUnavailableReason.CHANNEL_CLOSED, at = 9_000)
        val link = CarVehicleLink({ monitor }, "car-z", clock)
        link.up()
        link.onSensorEvent(early, current = mapOf(SensorType.SPEED to early))
        assertEquals(SensorLossReason.CHANNEL_CLOSED, monitor.recheck().gear.sensorsLost)

        // A new connection: an event from before it that :car no longer lists for the session is not a loss now.
        clock.advance(1_000)
        val next = CarVehicleLink({ monitor }, "car-z2", clock)
        next.up()
        next.onSensorEvent(early, current = emptyMap())
        assertNull(monitor.recheck().gear.sensorsLost)
    }

    @Test
    fun replayingTheSessionsStatusDeclaresWhatTheCarAlreadySaid() {
        val status = mapOf(
            SensorType.SPEED to started(SensorType.SPEED, at = 9_500),
            SensorType.GEAR to unavailable(SensorType.GEAR, SensorUnavailableReason.START_REJECTED, at = 9_600),
        )
        val link = CarVehicleLink({ monitor }, "car-r", clock)
        link.up()
        link.replay(status)
        assertEquals(SensorLossReason.START_REJECTED, link.sensorLoss)
        assertEquals(SensorLossReason.START_REJECTED, monitor.recheck().gear.sensorsLost)
    }

    /**
     * A consumer that is behind: the car went silent at 11 000 (its last message), and the worker only gets round to
     * the buffered liveness and the batch at 14 000. Stamped with receipt times, Park is not held at 14 000 (it would
     * have been, stamped "now").
     */
    @Test
    fun aSlowWorkerDoesNotExtendAHold() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val projection = MutableStateFlow(ProjectionState())
        val sensors = MutableSharedFlow<TimedSensorBatch>(extraBufferCapacity = 8)
        val heard = MutableStateFlow<Long?>(null)
        val coordinator = CarCoordinator(
            scope = backgroundScope,
            sources = MutableStateFlow(CarSource("test", projection, sensors, heard, simulated = false)),
            bridgeFactory = { l -> CarLinkBridge({ f.localMonitor }, f.vehicleClock, l) },
            home = f.controller.state,
            send = f.controller::onIntent,
            refreshMs = 60_000,
        )
        coordinator.start()
        f.vehicleClock.set(10_000)
        projection.value =
            ProjectionState(
                link = LinkState.Streaming(true),
                generation = 1,
                surface = SurfaceStatus(1, SurfacePhase.SHOWING, 1)
            )
        runCurrent()
        assertTrue(f.localMonitor.recheck().decision.restricted)

        // The car says Park and zero speed at 10 000 and is heard until 11 000; nothing is processed meanwhile.
        sensors.emit(TimedSensorBatch(SensorBatch(speedE3 = listOf(0), gear = listOf(SensorBatch.GEAR_PARK)), 10_000))
        f.vehicleClock.set(10_500)
        heard.value = 10_500
        f.vehicleClock.set(11_000)
        heard.value = 11_000
        // The worker is busy for three more seconds, then catches up.
        f.vehicleClock.set(14_000)
        runCurrent()
        val late = f.localMonitor.recheck()
        assertTrue("caught up at 14 000: ${late.decision}", late.decision.restricted)
        assertFalse(late.gear.held)
        assertEquals(GearHoldCode.NOT_HELD_LINK_SILENT, late.gear.hold)

        // The same car heard right up to now: held, so the restriction above came from the age, not the wiring.
        heard.value = 14_000
        runCurrent()
        assertTrue(f.localMonitor.recheck().gear.held)
    }
}
