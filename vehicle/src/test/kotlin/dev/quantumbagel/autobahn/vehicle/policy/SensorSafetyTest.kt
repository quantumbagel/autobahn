// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
import dev.quantumbagel.autobahn.vehicle.signals.AcceptResult
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.RejectReason
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Random

/**
 * A held Park must not outlive the sensor channel, and samples carry their receipt times. The rules behind that:
 * sensor channel lost, movement observable, optional car-data liveness, explicit receipt times.
 */
class SensorSafetyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val park = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)
    private val key = "safety/car/1"

    private class Rig(
        val resolver: GearDeliveryResolver = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE),
        key: String? = "safety/car/1",
    ) {
        val clock = ManualClock(100_000)
        val monitor = DrivingMonitor(
            SignalStore(SignalRegistry.standard(), clock), clock, carKey = key, gearDelivery = resolver,
        )

        fun up(session: String = "s1") = monitor.onLink(LinkEvent.LinkUp(session))
        fun at(ms: Long) = clock.set(100_000 + ms)
        val now: Long get() = clock.nowMs()

        fun put(id: SignalId, v: SignalValue, at: Long = now, source: SignalSource = CAR): AcceptResult =
            monitor.onSample(SignalSample(id, v, source, at))

        fun gear(p: GearPosition, at: Long = now, source: SignalSource = CAR) =
            put(Signals.GEAR, SignalValue.Gear(p), at, source)

        fun speed(kmh: Double, at: Long = now, source: SignalSource = CAR) =
            put(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), at, source)

        fun restricted(on: Boolean, at: Long = now) = put(Signals.DRIVING_RESTRICTED, SignalValue.Flag(on), at)

        /** [seconds] one-second steps in which only the link is heard (pings, video acknowledgements). */
        fun linkOnly(seconds: Int) = repeat(seconds) { clock.advance(1_000); monitor.onLinkAlive() }

        /** [seconds] one-second steps of a parked car that sends speed 0 every second, the link heard too. */
        fun parked(seconds: Int) = repeat(seconds) { clock.advance(1_000); monitor.onLinkAlive(); speed(0.0) }
        fun view(): VehicleView = monitor.recheck()
        fun decision(): DrivingDecision = view().decision
    }

    // ------------------------------------------------------------------ H2 as reported, and what the owner decided

    @Test
    fun h2_aChannelThatStallsWhilePingsAreAnsweredEndsTheHoldAtTheMovementLimit() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        assertEquals("within the default 10 s", park, r.decision())
        r.linkOnly(590) // pings and acknowledgements go on, no car data at all
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), r.decision())
        val g = r.view().gear
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, g.hold)
        assertEquals(600_000L, g.carDataAgeMs)
        assertEquals(600_000L, g.movementDataAgeMs)
        assertEquals(
            "No speed or driving status for 10 min. This car's limit is 10 s.",
            g.sentence,
        )
    }

    @Test
    fun h2_theSensorChannelBeingLostEndsTheHoldAtOnce() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.parked(120)
        assertEquals(park, r.decision())

        val d = r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        assertEquals(DrivingDecision.Unknown(UnknownCause.SENSORS_LOST), d)
        assertEquals(DrivingDecision.Unknown(UnknownCause.SENSORS_LOST), r.monitor.decision.value)
        assertEquals(DecisionCode.UNKNOWN_SENSORS_LOST, r.decision().code)
        assertEquals("Can't confirm Park. Your car stopped sending data.", r.decision().code.sentence)
        assertEquals(GearHoldCode.NOT_HELD_SENSORS_LOST, r.view().gear.hold)
        assertEquals(SensorLossReason.CHANNEL_CLOSED, r.monitor.sensorLoss)
        assertEquals(
            "Your car stopped sending data.",
            r.view().gear.sentence,
        )
        // Pings and acknowledgements go on for ten minutes: it never comes back.
        r.linkOnly(600)
        assertEquals(DrivingDecision.Unknown(UnknownCause.SENSORS_LOST), r.decision())
        assertTrue(r.decision().restricted)
    }

    @Test
    fun aFreshParkIsNotTrustedAfterTheChannelIsLostEither() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.monitor.onSensorChannelLost(SensorLossReason.START_REJECTED)
        assertEquals(
            "a Park report 0 ms old came over the channel that is gone",
            DrivingDecision.Unknown(UnknownCause.SENSORS_LOST),
            r.decision()
        )
    }

    @Test
    fun movementAfterTheLossIsStillSeen_fromAnySource() {
        val r = Rig().also { it.up() }
        r.gear(GearPosition.PARK)
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        r.speed(12.0, source = PHONE)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), r.decision())
    }

    @Test
    fun everyLossReasonHasAStableCodeAndAPlainSentence() {
        assertEquals(
            listOf("channel_closed", "channel_refused", "start_rejected", "start_unanswered"),
            SensorLossReason.entries.map { it.wire },
        )
        val snake = Regex("[a-z]+_[a-z_]+")
        SensorLossReason.entries.forEach {
            assertFalse(
                it.sentence,
                snake.containsMatchIn(it.sentence)
            ); assertTrue(it.sentence.endsWith("."))
        }
        assertEquals(listOf("gear", "speed", "parking_brake", "driving_status"), VehicleSensor.entries.map { it.wire })
    }

    @Test
    fun theLossLastsUntilTheChannelIsOpenedAgainOrTheLinkComesBack() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        r.clock.advance(1_000)
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
        assertNull(r.monitor.sensorLoss)
        assertEquals(
            "what it said before is gone: nothing to trust until it speaks",
            DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA),
            r.decision()
        )
        r.gear(GearPosition.PARK)
        r.speed(0.0)
        assertEquals(park, r.decision())

        // A new connection renegotiates its channels: the loss does not carry over.
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        r.monitor.onLink(LinkEvent.LinkDown("s1"))
        r.clock.advance(500)
        r.monitor.onLink(LinkEvent.LinkUp("s1"))
        assertNull(r.monitor.sensorLoss)
    }

    @Test
    fun aLossWhileNotConnectedOrFromAnEarlierConnectionIsIgnored() {
        val r = Rig()
        assertEquals(DrivingDecision.OffTrip, r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED))
        assertNull(r.monitor.sensorLoss)
        r.up()
        r.clock.advance(5_000)
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED, atMs = r.now - 6_000)
        assertNull("received before this connection began", r.monitor.sensorLoss)
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED, atMs = r.now + 9_000)
        assertEquals(
            "a future time is clamped: a loss always applies",
            SensorLossReason.CHANNEL_CLOSED,
            r.monitor.sensorLoss
        )
    }

    @Test
    fun anOpenedEventOlderThanTheLossCannotUndoIt() {
        val r = Rig().also { it.up() }
        r.clock.advance(1_000)
        val lostAt = r.now
        r.clock.advance(1_000)
        r.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED, atMs = lostAt)
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.SPEED), atMs = lostAt - 500)
        assertEquals(SensorLossReason.CHANNEL_CLOSED, r.monitor.sensorLoss)
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.SPEED), atMs = r.now + 1)
        assertEquals("from the future", SensorLossReason.CHANNEL_CLOSED, r.monitor.sensorLoss)
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.SPEED), atMs = r.now)
        assertNull(r.monitor.sensorLoss)
    }

    // ------------------------------------------------------------------ movement must stay observable

    @Test
    fun gearAloneWithNoSpeedOrStatusEverIsNotHeld() {
        val r = Rig().also { it.up() }
        r.gear(GearPosition.PARK)
        r.linkOnly(1)
        assertEquals("fresh Park is Park", park, r.decision())
        r.linkOnly(1)
        assertEquals(park, r.decision())
        r.linkOnly(1) // 3 s old
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), r.decision())
        assertEquals(GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL, r.view().gear.hold)
        assertFalse(r.view().gear.movementObservable)
        r.linkOnly(600)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), r.decision())
    }

    @Test
    fun gearThenSpeedZeroEverySecondIsHeld_gearThenSpeedOnceThenQuietIsHeldOnlyForTheLimit() {
        val r = Rig().also { it.up() }
        r.gear(GearPosition.PARK)
        r.speed(0.0)
        r.parked(300)
        assertEquals(park, r.decision())
        assertTrue(r.view().gear.movementObservable)
        assertEquals(GearHoldCode.HELD, r.view().gear.hold)

        val q = Rig().also { it.up() }
        q.gear(GearPosition.PARK)
        q.speed(0.0)
        q.linkOnly(10)
        assertEquals(park, q.decision())
        q.linkOnly(1)
        assertTrue(q.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, q.view().gear.hold)
    }

    /** The sequence the app's `CarCoordinatorTest` feeds: one batch, then the source's 500 ms liveness, eight times. */
    private fun appCoordinatorSequence(batch: Rig.() -> Unit): Rig = Rig().also {
        it.up()
        it.batch()
        repeat(8) { _ -> it.clock.advance(500); it.monitor.onLinkAlive() }
    }

    @Test
    fun anOnChangeCarThatAlsoDeliversSpeedKeepsParkOnTheAppsFiveHundredMsLiveness() {
        val r = appCoordinatorSequence { gear(GearPosition.PARK); speed(0.0) }
        assertEquals(park, r.decision())
        assertTrue(r.view().gear.held)
    }

    @Test
    fun aGearOnlyBatchIsNotHeldBecauseMovementCannotBeSeen() {
        val r = appCoordinatorSequence { gear(GearPosition.PARK) }
        assertTrue(r.decision().restricted)
        assertEquals(false, r.view().gear.held)
        assertEquals(false, r.view().gear.movementObservable)
    }

    @Test
    fun theDrivingRestrictedStatusAloneAlsoMakesMovementObservable() {
        val r = Rig().also { it.up() }
        r.gear(GearPosition.PARK)
        r.restricted(false)
        repeat(30) { r.linkOnly(1); r.restricted(false) }
        assertEquals(park, r.decision())
    }

    @Test
    fun theOrderOfGearAndSpeedDoesNotMatter() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.clock.advance(5_000)
        r.gear(GearPosition.PARK)
        r.parked(30)
        assertEquals(park, r.decision())
    }

    @Test
    fun declaringSpeedOrStatusOnTheSensorChannelIsEnoughWithoutAReading() {
        val r = Rig().also { it.up() }
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
        assertEquals(
            mapOf(
                VehicleSensor.GEAR to true,
                VehicleSensor.SPEED to true,
                VehicleSensor.PARKING_BRAKE to false,
                VehicleSensor.DRIVING_STATUS to false
            ), r.monitor.sensorsProvided
        )
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        assertEquals("the Park report itself is the newest reading, for the limit", park, r.decision())
        r.linkOnly(1)
        assertEquals(
            "declared, but nothing sent: a declaration is not a reading",
            GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE,
            r.view().gear.hold
        )
        assertEquals(
            "No speed or driving status since Park. This car's limit is 10 s.",
            r.view().gear.sentence,
        )
    }

    @Test
    fun aCarThatSaysItProvidesOnlyGearAndBrakeIsNotHeld() {
        val r = Rig().also { it.up() }
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.PARKING_BRAKE))
        r.gear(GearPosition.PARK)
        r.linkOnly(30)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), r.decision())
        assertEquals(GearHoldCode.NOT_HELD_NO_MOVEMENT_SIGNAL, r.view().gear.hold)
    }

    @Test
    fun perSensorAvailabilityCanBeDeclaredOneAtATime() {
        val r = Rig().also { it.up() }
        r.monitor.onSensorAvailability(VehicleSensor.SPEED, false)
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        assertTrue(r.decision().restricted)
        r.monitor.onSensorAvailability(VehicleSensor.DRIVING_STATUS, true)
        r.monitor.onLinkAlive()
        assertEquals(park, r.decision())
    }

    @Test
    fun onlyTrustedRealReadingsShowMovementCanBeSeen() {
        val phone = Rig().also { it.up() }
        phone.gear(GearPosition.PARK)
        phone.speed(0.0, source = PHONE)
        phone.linkOnly(10)
        assertTrue("an untrusted speed is not the car's sensor channel", phone.decision().restricted)

        val unknown = Rig().also { it.up() }
        unknown.gear(GearPosition.PARK)
        unknown.put(Signals.SPEED, SignalValue.Unknown(UnknownReason.NOT_REPORTED))
        unknown.linkOnly(10)
        assertTrue("'not reported' says the car has no speed", unknown.decision().restricted)
    }

    @Test
    fun aSpeedFromAnEarlierConnectionOrBeforeALossDoesNotCount() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.monitor.onLink(LinkEvent.LinkDown("s1"))
        r.clock.advance(500)
        r.up()
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        assertTrue("the speed was delivered in the previous connection", r.decision().restricted)

        val lost = Rig().also { it.up() }
        lost.speed(0.0)
        lost.monitor.onSensorChannelLost(SensorLossReason.CHANNEL_CLOSED)
        lost.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR))
        lost.gear(GearPosition.PARK)
        lost.linkOnly(10)
        assertTrue(lost.decision().restricted)
    }

    @Test
    fun theMovementRuleDoesNotTouchPeriodicCarsOrFreshReadings() {
        val periodic = Rig(GearDeliveryResolver(InMemoryGearDeliveryStore().also { }, BuiltInCars.NONE)).also {
            it.resolver.setSetting(key, GearDeliverySetting.PERIODIC)
            it.up()
        }
        periodic.gear(GearPosition.PARK)
        assertEquals("fresh readings count as always", park, periodic.decision())
        periodic.clock.advance(2_001)
        assertTrue(periodic.decision().restricted)
    }

    // ------------------------------------------------------------------ the movement-data limit (always on)

    @Test
    fun theMovementLimitIsOnByDefaultAtTenSecondsAndCannotBeTurnedOff() {
        val r = Rig()
        assertEquals(10_000L, r.resolver.movementRequirement(key))
        assertFalse(r.resolver.hasMovementRequirementSet(key))
        assertEquals(10_000L, r.resolver.movementRequirement(null))
        r.up()
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.linkOnly(10)
        assertEquals("exactly at the limit", park, r.decision())
        assertEquals(10_000L, r.view().gear.movementRequiredWithinMs)
        r.linkOnly(1)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, r.view().gear.hold)
        assertTrue(r.decision().restricted)
        // null is "back to the default", never "off"
        assertTrue(r.resolver.setMovementRequirement(key, null))
        assertEquals(10_000L, r.resolver.movementRequirement(key))
    }

    @Test
    fun aPerCarLimitIsUsed() {
        val r = Rig()
        assertTrue(r.resolver.setMovementRequirement(key, 60_000))
        r.up()
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.linkOnly(60)
        assertEquals("exactly at the limit", park, r.decision())
        assertEquals(60_000L, r.view().gear.movementRequiredWithinMs)
        r.linkOnly(1)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), r.decision())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, r.view().gear.hold)
        assertEquals(
            "No speed or driving status for 1 min. This car's limit is 1 min.",
            r.view().gear.sentence,
        )
        // Widening the limit afterwards never revives the report that lapsed; a new report gets the new limit.
        assertTrue(r.resolver.setMovementRequirement(key, 120_000))
        assertTrue(r.decision().restricted)
        r.gear(GearPosition.PARK)
        r.linkOnly(100)
        assertEquals(park, r.decision())
        // Narrowing it applies at once.
        assertTrue(r.resolver.setMovementRequirement(key, 30_000))
        assertTrue(r.decision().restricted)
    }

    @Test
    fun onlySpeedOrDrivingStatusReadingsKeepTheHold_notCarDataNightModeOrTheBrake() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        repeat(30) {
            r.clock.advance(1_000)
            r.monitor.onLinkAlive()
            r.monitor.onCarDataAlive() // a batch with nothing we map
            r.put(Signals.NIGHT, SignalValue.Flag(true))
            r.put(Signals.PARKING_BRAKE, SignalValue.Flag(true))
        }
        assertTrue("the car was talking, but not about movement", r.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, r.view().gear.hold)
        assertTrue(r.view().gear.carDataAgeMs!! == 0L)
        // Speed resumes: the car was not observable for 30 s, so only a new Park report holds again.
        r.speed(0.0)
        r.monitor.onLinkAlive()
        assertTrue(r.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, r.view().gear.hold)
        r.gear(GearPosition.PARK)
        assertEquals(park, r.decision())
        r.parked(30)
        assertEquals(GearHoldCode.HELD, r.view().gear.hold)
    }

    @Test
    fun theLimitIsValidatedPersistedAndPerCar() {
        val path = folder.root.toPath().resolve("gear.json")
        val a = GearDeliveryResolver(FileGearDeliveryStore.open(path), BuiltInCars.NONE)
        assertFalse(a.setMovementRequirement(key, GearDeliveryResolver.MIN_MOVEMENT_WITHIN_MS - 1))
        assertFalse(a.setMovementRequirement(key, GearDeliveryResolver.MAX_MOVEMENT_WITHIN_MS + 1))
        assertFalse(a.hasMovementRequirementSet(key))
        assertTrue(a.setMovementRequirement(key, 30_000))
        val b = GearDeliveryResolver(FileGearDeliveryStore.open(path), BuiltInCars.NONE)
        assertEquals(30_000L, b.movementRequirement(key))
        assertEquals("another car is not affected", 10_000L, b.movementRequirement("other/car/1"))
        b.forgetLearned(key)
        assertEquals("forgetting what was learned keeps the person's choice", 30_000L, b.movementRequirement(key))
        assertTrue(b.setMovementRequirement(key, null))
        assertEquals(
            10_000L,
            GearDeliveryResolver(FileGearDeliveryStore.open(path), BuiltInCars.NONE).movementRequirement(key)
        )
        assertTrue(GearDeliveryResolver(FileGearDeliveryStore.open(path)).record(key).isDefault)
    }

    @Test
    fun anOlderFileWithTheOffByDefaultCarDataRuleStillLoadsAndItsValueIsClamped() {
        val path = folder.root.toPath().resolve("gear.json")
        java.nio.file.Files.write(
            path,
            ("""{"schema":1,"cars":{""" +
                    """"a/one/1":{"setting":"on_change","carDataWithinMs":1000},""" +
                    """"a/hour/1":{"carDataWithinMs":3600000},""" +
                    """"a/half/1":{"carDataWithinMs":30000},""" +
                    """"a/null/1":{"learned":"periodic","carDataWithinMs":null},""" +
                    """"a/absent/1":{"learned":"on_change"}}}""").toByteArray(),
        )
        val store = FileGearDeliveryStore.open(path)
        assertNull(store.loadProblem)
        val r = GearDeliveryResolver(store, BuiltInCars.NONE)
        assertEquals("1 s was allowed before; the least now is 3 s", 3_000L, r.movementRequirement("a/one/1"))
        assertEquals(GearDeliverySetting.ON_CHANGE, r.setting("a/one/1"))
        assertEquals("1 h was allowed before; the most now is 10 min", 600_000L, r.movementRequirement("a/hour/1"))
        assertEquals(30_000L, r.movementRequirement("a/half/1"))
        assertEquals("off before: the default now", 10_000L, r.movementRequirement("a/null/1"))
        assertEquals(LearnedDelivery.PERIODIC, r.learned("a/null/1"))
        assertEquals(10_000L, r.movementRequirement("a/absent/1"))
        // Rewritten under the same field name, so the file stays readable by the same schema.
        assertTrue(r.setMovementRequirement("a/half/1", 20_000))
        val text = String(java.nio.file.Files.readAllBytes(path), Charsets.UTF_8)
        assertTrue(text, text.contains("\"carDataWithinMs\":20000"))
        assertTrue(text, text.contains("\"schema\":1"))
    }

    @Test
    fun theQuietSentenceNeedsAThresholdNotJustAnyAge_andOnlyALimitAboveItAllowsIt() {
        val r = Rig().also { it.resolver.setMovementRequirement(key, 60_000); it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.linkOnly(29)
        assertFalse(r.view().gear.carDataQuiet)
        assertEquals(
            "Park reported 29 s ago, no movement since. This car hasn't repeated its gear.",
            r.view().gear.sentence
        )
        r.linkOnly(2)
        assertTrue(r.view().gear.carDataQuiet)
        assertTrue(
            r.view().gear.sentence,
            r.view().gear.sentence.startsWith(
                "No data from your car for 31 s. Park is kept for up to 1 min."
            ),
        )
    }

    @Test
    fun aCarThatDeclaredSensorsButNeverSentAnythingIsReportedAsSuch() {
        val r = Rig().also { it.up() }
        r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
        // gear Park stamped at connection start, then nothing from the car: the Park itself is car data.
        r.gear(GearPosition.PARK)
        r.linkOnly(60)
        assertEquals(60_000L, r.view().gear.carDataAgeMs)
        val none = Rig().also { it.up() }
        none.monitor.onSensorChannelOpened(setOf(VehicleSensor.SPEED))
        assertTrue(none.view().gear.noCarDataYet)
    }

    // ------------------------------------------------------------------ M2: explicit receipt times

    @Test
    fun aBusyConsumerDoesNotStretchTheHold_whenItPassesTheReceiptTime() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        val lastReal = r.now
        r.monitor.onLinkAlive(lastReal) // the last message really received
        // The worker is busy for 4.4 s; the next "tick" it processes was received at lastReal + 0.4 s.
        r.clock.advance(4_400)
        r.monitor.onLinkAlive(lastReal + 400)
        assertTrue("received 4 s ago: the hold has run out, whenever it was processed", r.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_LINK_SILENT, r.view().gear.hold)
        // The stamp-at-processing behaviour the review measured:
        r.monitor.onLinkAlive()
        assertEquals("(documented) a caller that stamps late gets a late hold", park, r.decision())
    }

    @Test
    fun aDelayedDeliveryFakeCannotStretchAHoldBeyondTwoSecondsFromTheLastReceipt() {
        // Messages are received at fixed times R and processed at R + a random delay (up to 3 s, in receipt order's
        // processing order). Whenever one is processed, the decision must follow the receipt times seen so far.
        for (seed in 1L..40L) {
            val rnd = Random(seed)
            val r = Rig().also { it.up() }
            r.monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED))
            val gearReceived = r.now
            r.gear(GearPosition.PARK, at = gearReceived)
            data class Msg(val receivedAt: Long, val processedAt: Long)

            val msgs = (1..12).map { i ->
                val received = gearReceived + i * 500L
                Msg(received, received + rnd.nextInt(3_001))
            }.sortedBy { it.processedAt }
            var latestReceipt = Long.MIN_VALUE
            for (m in msgs) {
                if (m.processedAt > r.now) r.clock.set(m.processedAt)
                if (m.receivedAt <= r.now) {
                    r.monitor.onLinkAlive(m.receivedAt)
                    latestReceipt = maxOf(latestReceipt, m.receivedAt)
                }
                val expectHeld = r.now - latestReceipt <= 2_000
                assertEquals(
                    "seed $seed processed at ${m.processedAt - gearReceived} (latest receipt ${latestReceipt - gearReceived})",
                    expectHeld, r.decision() == park,
                )
            }
            // Everything processed; the last receipt was at +6 s, so by +8.001 s the hold is over, however late.
            r.clock.set(maxOf(r.now, gearReceived + 8_001))
            assertTrue("seed $seed", r.decision().restricted)
        }
    }

    @Test
    fun aFutureReceiptTimeIsRefusedAndNeverLengthensAHold() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.clock.advance(5_000)
        r.monitor.onLinkAlive(r.now + 60_000)
        r.monitor.onCarDataAlive(r.now + 60_000)
        assertTrue(r.decision().restricted)
        assertEquals(
            "the refused reports left no liveness at all",
            GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS,
            r.view().gear.hold
        )
        val future = r.speed(0.0, at = r.now + 1)
        assertEquals(RejectReason.FROM_FUTURE, (future as AcceptResult.Rejected).reason)
    }

    @Test
    fun outOfOrderArrivalIsDeterministic_theLatestReceiptWins() {
        val r = Rig().also { it.up() }
        r.speed(0.0)
        r.gear(GearPosition.PARK)
        r.clock.advance(10_000)
        val t = r.now
        r.monitor.onLinkAlive(t - 500)
        r.monitor.onLinkAlive(t - 3_000) // arrives later, was received earlier
        r.monitor.onLinkAlive(t - 9_000)
        assertEquals(park, r.decision())
        r.clock.advance(1_501) // t - 500 is now 2 001 ms old
        assertTrue(r.decision().restricted)
        // orders agree
        val orders = listOf(listOf(0L, 1L, 2L), listOf(2L, 1L, 0L), listOf(1L, 0L, 2L))
        val times = listOf(-500L, -3_000L, -9_000L)
        val outcomes = orders.map { order ->
            val q = Rig().also { it.up() }
            q.speed(0.0); q.gear(GearPosition.PARK); q.clock.advance(10_000)
            order.forEach { q.monitor.onLinkAlive(q.now + times[it.toInt()]) }
            q.clock.advance(1_000)
            q.decision()
        }
        assertEquals(1, outcomes.toSet().size)
    }

    @Test
    fun shuffledArrivalOfTheSameReceiptTimesGivesTheSameDecision() {
        for (seed in 1L..40L) {
            val rnd = Random(seed)
            val events = buildList<(Rig) -> Unit> {
                add { it.speed(0.0, at = it.now - 20_000) }
                add { it.gear(GearPosition.PARK, at = it.now - 20_000) }
                for (k in 0..19) add { r -> r.monitor.onLinkAlive(r.now - 20_000 + k * 1_000L) }
                // speed every 3 s, processed in any order (an older one is superseded in the store, yet still counts)
                for (k in 1..6) add { r -> r.speed(0.0, at = r.now - 20_000 + k * 3_000L) }
                add { it.monitor.onCarDataAlive(it.now - 15_000) }
            }
            val outcomes = HashSet<DrivingDecision>()
            repeat(6) {
                val r = Rig().also { it.up() }
                r.clock.advance(21_000)
                // samples first (they must exist before liveness matters), liveness shuffled
                val head = events.take(2)
                val tail = events.drop(2).shuffled(rnd)
                (head + tail).forEach { e -> e(r) }
                outcomes += r.decision()
            }
            assertEquals("seed $seed", setOf<DrivingDecision>(park), outcomes)
        }
    }

    @Test
    fun aStaleBatchFromAnEarlierConnectionCannotExtendOrProveAnythingWhateverWhenItIsProcessed() {
        val r = Rig().also { it.up("car-1") }
        r.clock.advance(3_000)
        val staleStamp = r.now - 100 // the car-1 batch, received while car-1 was up
        r.monitor.onLink(LinkEvent.LinkDown("car-1"))
        r.clock.advance(400)
        r.monitor.onLink(LinkEvent.LinkUp("car-2"))
        // car-1's last batch (gear Park and a speed) is only processed now, 500 ms after it was received.
        r.gear(GearPosition.PARK, at = staleStamp)
        r.speed(0.0, at = staleStamp)
        assertEquals(
            "Park evidence from an earlier connection never counts, not even while fresh",
            DrivingDecision.Unknown(UnknownCause.ZERO_SPEED_ONLY),
            r.decision(),
        )
        r.monitor.onLinkAlive()
        r.clock.advance(1_501)
        r.monitor.onLinkAlive()
        assertEquals(
            "nothing holds it: it is older than this connection",
            DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA),
            r.decision()
        )
        assertEquals(GearHoldCode.NOT_HELD_LINK_INTERRUPTED, r.view().gear.hold)
        assertFalse("its speed does not make movement observable for car-2", r.view().gear.movementObservable)
        assertTrue("and it is not car data", r.view().gear.noCarDataYet)
        // an untrusted contrary reading is taken whenever it is processed
        assertTrue(r.speed(5.0, at = staleStamp, source = PHONE) is AcceptResult.Accepted)
    }

    @Test
    fun theLinkUpTimeCanBePassedToo_andIsClampedToNow() {
        val r = Rig()
        r.clock.advance(5_000)
        r.monitor.onLink(LinkEvent.LinkUp("s1"), atMs = r.now - 1_000)
        assertTrue(
            "received while the link was up, before the event was processed",
            r.gear(GearPosition.PARK, at = r.now - 500) is AcceptResult.Accepted
        )
        val q = Rig()
        q.clock.advance(5_000)
        q.monitor.onLink(LinkEvent.LinkUp("s1"), atMs = q.now + 60_000)
        assertEquals(LinkState.Connected("s1"), q.monitor.linkState)
        assertTrue(q.gear(GearPosition.PARK) is AcceptResult.Accepted)
    }
}
