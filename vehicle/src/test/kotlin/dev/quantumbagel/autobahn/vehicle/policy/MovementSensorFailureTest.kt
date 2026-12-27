// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Movement must be observable" has to stay true: a delivered speed or driving-status reading stops counting once that
 * sensor is reported unavailable, and a hold that ended does not come back on an old gear report.
 */
class MovementSensorFailureTest {
    private val park = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)

    private class Rig {
        val clock = ManualClock(100_000)
        val monitor = DrivingMonitor(
            SignalStore(SignalRegistry.standard(), clock), clock, carKey = "move/car/1",
            gearDelivery = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE),
        )

        fun up(session: String = "s1") = monitor.onLink(LinkEvent.LinkUp(session))
        val now: Long get() = clock.nowMs()

        fun gear(p: GearPosition, at: Long = now) =
            monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(p), CAR, at))

        fun speed(kmh: Double, at: Long = now) =
            monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), CAR, at))

        fun status(restricted: Boolean, at: Long = now) =
            monitor.onSample(SignalSample(Signals.DRIVING_RESTRICTED, SignalValue.Flag(restricted), CAR, at))

        /** [seconds] one-second steps in which only the link is heard. */
        fun linkOnly(seconds: Int) = repeat(seconds) { clock.advance(1_000); monitor.onLinkAlive() }
        fun view(): VehicleView = monitor.recheck()
        fun decision(): DrivingDecision = view().decision

        /** Connected; Park, speed 0 and driving status delivered once; then 5 s of link only: a held Park. */
        fun heldWithBoth(): Rig {
            up()
            gear(GearPosition.PARK)
            speed(0.0)
            status(false)
            linkOnly(5)
            return this
        }
    }

    private fun Rig.assertHeld() {
        assertEquals(park, decision())
        assertEquals(GearHoldCode.HELD, view().gear.hold)
    }

    private fun Rig.failSpeed() = monitor.onSensorAvailability(VehicleSensor.SPEED, false)
    private fun Rig.failStatus() = monitor.onSensorAvailability(VehicleSensor.DRIVING_STATUS, false)

    // ------------------------------------------------------------------ the four cases asked for

    @Test
    fun speedFailsWhileDrivingStatusIsStillAvailableTheHoldContinuesAndSaysSo() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        repeat(20) { r.linkOnly(1); r.status(false) } // driving status keeps arriving
        r.assertHeld()
        val g = r.view().gear
        assertTrue(g.movementObservable)
        assertEquals(setOf(VehicleSensor.SPEED), g.movementUnavailable)
        assertTrue(
            g.sentence,
            g.sentence.contains("Speed data stopped. Driving status still works.")
        )
        assertTrue(g.sentence, g.sentence.contains("Park reported"))
    }

    @Test
    fun drivingStatusFailingWhileSpeedIsStillAvailableIsTheMirrorCase() {
        val r = Rig().heldWithBoth()
        r.failStatus()
        repeat(20) { r.linkOnly(1); r.speed(0.0) }
        r.assertHeld()
        assertTrue(r.view().gear.sentence.contains("Driving status stopped. Speed data still works."))
    }

    @Test
    fun whenBothFailAHeldParkEndsAtOnceWithItsOwnCodeAndSentence() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.assertHeld()
        r.failStatus()

        val view = r.view()
        assertTrue("${view.decision}", view.decision is DrivingDecision.Unknown)
        assertTrue(view.decision.restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, view.gear.hold)
        assertEquals("not_held_movement_lost", view.gear.holdCode)
        assertFalse(view.gear.movementObservable)
        assertEquals(setOf(VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS), view.gear.movementUnavailable)
        assertEquals(
            "Speed and driving status stopped.",
            view.gear.sentence,
        )
        r.linkOnly(60)
        assertTrue("liveness alone never brings it back", r.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, r.view().gear.hold)
    }

    @Test
    fun speedReturningWithoutANewGearReportIsStillUnknown() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.failStatus()
        r.clock.advance(1_000)
        r.speed(0.0)
        r.linkOnly(30)

        val view = r.view()
        assertTrue("${view.decision}", view.decision is DrivingDecision.Unknown)
        assertTrue(view.gear.movementObservable)
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, view.gear.hold)
        assertTrue(view.gear.sentence, view.gear.sentence.contains("Gear not reported since."))
    }

    @Test
    fun aFreshParkReportAfterMovementReturnsIsVerifiedParkAndThenHeldAgain() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.failStatus()
        r.clock.advance(1_000)
        r.speed(0.0)
        r.linkOnly(5)
        assertTrue(r.decision().restricted)

        r.gear(GearPosition.PARK)
        assertEquals(park, r.decision())
        assertEquals(GearHoldCode.FRESH, r.view().gear.hold)
        repeat(30) { r.linkOnly(1); r.speed(0.0) }
        r.assertHeld()
    }

    // ------------------------------------------------------------------ the edges of the rule

    @Test
    fun aSensorThatOnlyEverDeliveredAndThenFailsLeavesNothingObservable() {
        val r = Rig().apply { up(); gear(GearPosition.PARK); speed(0.0); linkOnly(5) }
        r.assertHeld()
        r.failSpeed()
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, r.view().gear.hold)
        assertTrue(r.decision().restricted)
    }

    @Test
    fun aSensorThatWasOnlyDeclaredAndFailsLeavesNothingObservable() {
        val r = Rig().apply { up(); gear(GearPosition.PARK) }
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
        r.linkOnly(5)
        r.assertHeld()
        r.failSpeed()
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, r.view().gear.hold)
        assertTrue(r.decision().restricted)
    }

    @Test
    fun aReadingReceivedBeforeTheFailureDoesNotBringTheSensorBack() {
        val r = Rig().apply { up(); gear(GearPosition.PARK); speed(0.0); linkOnly(5) }
        r.clock.advance(1_000)
        r.failSpeed()
        // A speed reading received half a second before the failure, handled late.
        r.speed(0.0, at = r.now - 500)
        assertFalse(r.view().gear.movementObservable)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, r.view().gear.hold)
    }

    @Test
    fun aFailureReceivedBeforeAReadingThatWasDeliveredLaterDoesNotRemoveIt() {
        val r = Rig().apply { up(); gear(GearPosition.PARK); speed(0.0); linkOnly(5) }
        r.speed(0.0)
        // The head unit's error was received a second before that reading; the sensor demonstrably still delivers.
        r.monitor.onSensorAvailability(VehicleSensor.SPEED, false, atMs = r.now - 1_000)
        r.linkOnly(5)
        r.assertHeld()
        assertTrue(r.view().gear.movementUnavailable.isEmpty())
    }

    @Test
    fun aSensorDeclaredAvailableAgainBringsObservabilityBackButNotTheOldGear() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.failStatus()
        r.clock.advance(1_000)
        r.monitor.onSensorAvailability(VehicleSensor.SPEED, true)
        assertTrue(r.view().gear.movementObservable)
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, r.view().gear.hold)
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        r.assertHeld()
    }

    @Test
    fun speedAboveZeroStillOverridesAtOnceWhileOneSensorIsDown() {
        val r = Rig().heldWithBoth()
        r.failStatus()
        r.speed(12.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), r.decision())
    }

    @Test
    fun aNewConnectionStartsClean() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.failStatus()
        r.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        r.clock.advance(1_000)
        r.up("s2")
        r.gear(GearPosition.PARK)
        r.speed(0.0)
        r.linkOnly(5)
        r.assertHeld()
        assertTrue(r.view().gear.movementUnavailable.isEmpty())
    }

    @Test
    fun theFirstMovementSignalInAConnectionNeverRequiresAGearReportAfterIt() {
        // Gear first, speed after: the common order, and the one the app's tests use.
        val r = Rig().apply { up(); gear(GearPosition.PARK); clock.advance(100); speed(0.0); linkOnly(5) }
        r.assertHeld()
    }

    @Test
    fun anOlderGearReportIsNotHeldEvenIfItIsTheOnlyOne() {
        val r = Rig().heldWithBoth()
        r.failSpeed()
        r.failStatus()
        r.clock.advance(5_000)
        r.status(false)
        r.linkOnly(5)
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, r.view().gear.hold)
        assertTrue(r.decision().restricted)
    }

    // ------------------------------------------------------------------ the loss detail codes

    @Test
    fun theTwoNewLossCausesRideAsDetailCodesOnTheExistingReasons() {
        assertEquals(
            listOf("head_unit_error_reported", "channel_open_unanswered"),
            SensorLossDetail.entries.map { it.wire })
        assertEquals(SensorLossReason.START_REJECTED, SensorLossDetail.HEAD_UNIT_ERROR_REPORTED.nearestReason)
        assertEquals(SensorLossReason.CHANNEL_REFUSED, SensorLossDetail.CHANNEL_OPEN_UNANSWERED.nearestReason)
        // The enum a caller switches over is unchanged.
        assertEquals(
            listOf("channel_closed", "channel_refused", "start_rejected", "start_unanswered"),
            SensorLossReason.entries.map { it.wire },
        )
    }

    @Test
    fun aLossWithADetailCodeIsALossAtOnceAndTheExplanationCarriesBoth() {
        val r = Rig().heldWithBoth()
        r.monitor.onSensorChannelLost(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED)
        val g = r.view().gear
        assertTrue(r.decision().restricted)
        assertEquals(DrivingDecision.Unknown(UnknownCause.SENSORS_LOST), r.decision())
        assertEquals(SensorLossReason.START_REJECTED, g.sensorsLost)
        assertEquals(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED, g.sensorsLostDetail)
        assertEquals(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED, r.monitor.sensorLossDetail)
        assertEquals("Your car reported a sensor error.", g.lossSentence)
        assertEquals(GearHoldCode.NOT_HELD_SENSORS_LOST, g.hold)
    }

    @Test
    fun anUnansweredChannelOpenHasItsOwnSentenceAndAPlainLossKeepsTheReasonsSentence() {
        val unanswered = Rig().heldWithBoth()
        unanswered.monitor.onSensorChannelLost(SensorLossDetail.CHANNEL_OPEN_UNANSWERED)
        assertEquals(SensorLossReason.CHANNEL_REFUSED, unanswered.view().gear.sensorsLost)
        assertEquals(
            "Your car never started sending sensor data.",
            unanswered.view().gear.lossSentence,
        )

        val plain = Rig().heldWithBoth()
        plain.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        assertNull(plain.view().gear.sensorsLostDetail)
        assertEquals(SensorLossReason.CHANNEL_CLOSED.sentence, plain.view().gear.lossSentence)
    }

    @Test
    fun theDetailEndsWithTheLossAndANewConnection() {
        val r = Rig().heldWithBoth()
        r.monitor.onSensorChannelLost(SensorLossDetail.HEAD_UNIT_ERROR_REPORTED)
        r.clock.advance(1_000)
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
        assertNull(r.monitor.sensorLossDetail)
        assertNull(r.monitor.sensorLoss)
        r.monitor.onSensorChannelLost(SensorLossDetail.CHANNEL_OPEN_UNANSWERED)
        r.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        r.clock.advance(1_000)
        r.up("s2")
        assertNull(r.monitor.sensorLossDetail)
    }

    // ------------------------------------------------------------------ words

    @Test
    fun noNewSentenceContainsAnEnumNameOrAnUnderscoredIdentifier() {
        val sentences = listOf(
            GearExplanation(
                DeliveryMode.ON_CHANGE,
                DeliverySource.LEARNED,
                GearHoldCode.NOT_HELD_MOVEMENT_LOST,
                GearPosition.PARK,
                1_000,
                movementObservable = false,
            ).sentence,
            GearExplanation(
                DeliveryMode.ON_CHANGE,
                DeliverySource.LEARNED,
                GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED,
                GearPosition.PARK,
                1_000,
            ).sentence,
            GearExplanation(
                DeliveryMode.ON_CHANGE, DeliverySource.LEARNED, GearHoldCode.HELD, GearPosition.PARK, 1_000,
                movementUnavailable = setOf(VehicleSensor.SPEED),
            ).sentence,
        ) + SensorLossDetail.entries.map { it.sentence }
        val names = (SensorLossDetail.entries.map { it.name } + GearHoldCode.entries.map { it.name } +
                VehicleSensor.entries.map { it.name })
        sentences.forEach { s ->
            assertFalse(s, s.contains('_'))
            names.forEach { assertFalse("$s contains $it", s.contains(it)) }
        }
    }
}
