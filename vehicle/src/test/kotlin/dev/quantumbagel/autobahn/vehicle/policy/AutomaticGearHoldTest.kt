// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
import dev.quantumbagel.autobahn.vehicle.automation.AutomationEngine
import dev.quantumbagel.autobahn.vehicle.automation.InMemoryRunLedger
import dev.quantumbagel.autobahn.vehicle.automation.RecordingActionExecutor
import dev.quantumbagel.autobahn.vehicle.automation.RuleChange
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Automatic gear delivery: a car nobody has said anything about keeps a trusted Park report while the link is live,
 * until it is seen repeating its gear; every other safeguard stays.
 */
class AutomaticGearHoldTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val park = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)

    private class Car(
        val resolver: GearDeliveryResolver = GearDeliveryResolver(InMemoryGearDeliveryStore()),
        carKey: String? = null,
        profile: VehicleProfile = VehicleProfile.DEFAULT,
        startMs: Long = 10_000,
    ) {
        val clock = ManualClock(startMs)
        val store = SignalStore(SignalRegistry.standard(), clock)
        val monitor = DrivingMonitor(store, clock, profile = profile, carKey = carKey, gearDelivery = resolver)

        fun connect(session: String = "s1"): LinkState {
            val state = monitor.onLink(LinkEvent.LinkUp(session))
            // The car says it provides speed and driving status: movement is observable (the rule under test elsewhere).
            monitor.onSensorChannelOpened(setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS))
            return state
        }

        fun gear(p: GearPosition, source: SignalSource = CAR) =
            monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(p), source, clock.nowMs()))

        fun speed(kmh: Double) = monitor.onSample(
            SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), CAR, clock.nowMs()),
        )

        fun restricted(on: Boolean) =
            monitor.onSample(SignalSample(Signals.DRIVING_RESTRICTED, SignalValue.Flag(on), CAR, clock.nowMs()))

        /** [seconds] one-second ticks; each reports the link alive, then runs [each]. */
        fun live(seconds: Int, each: (Int) -> Unit = {}) {
            repeat(seconds) {
                clock.advance(1_000)
                monitor.onLinkAlive()
                each(it)
            }
        }

        /** [live], for a parked car that sends speed 0 every second (a held Park needs speed or driving status). */
        fun parked(seconds: Int) = live(seconds) { speed(0.0) }

        fun decision(): DrivingDecision = monitor.recheck().decision
        fun gearInfo(): GearExplanation = monitor.recheck().gear
    }

    // ------------------------------------------------------------------ the owner's scenarios

    @Test
    fun anUndeterminedCarKeepsASingleParkReportForTenMinutesWhileItSendsSpeed() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.monitor.onLinkAlive()
        car.live(600) {
            car.speed(0.0)
            if (it % 100 == 99) assertEquals("after ${it + 1} s", park, car.decision())
        }
        assertEquals(park, car.decision())

        val info = car.gearInfo()
        assertEquals(DeliveryMode.UNDETERMINED, info.mode)
        assertEquals(DeliverySource.ASSUMED_UNDETERMINED, info.source)
        assertEquals(GearHoldCode.HELD, info.hold)
        assertTrue(info.held)
        assertEquals(GearPosition.PARK, info.lastReport)
        assertEquals(600_000L, info.lastReportAgeMs)
        assertEquals(
            "Park reported 10 min ago, no movement since. This car hasn't repeated its gear.",
            info.sentence,
        )
    }

    @Test
    fun theSameCarDropsToUnknownWhenTheLinkGoesQuietBeyondTheWindow() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.parked(600)
        assertEquals(park, car.decision())

        car.clock.advance(2_000)
        assertEquals("still inside the window", park, car.decision())
        car.clock.advance(1)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        assertEquals(GearHoldCode.NOT_HELD_LINK_SILENT, car.gearInfo().hold)
        assertFalse(car.gearInfo().held)

        car.monitor.onLinkAlive()
        assertEquals("traffic again, and nothing contradicts the Park report", park, car.decision())
    }

    @Test
    fun withNoLivenessReportsAtAllNothingIsHeldAsToday() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.clock.advance(2_001)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        assertEquals(GearHoldCode.NOT_HELD_NO_LIVENESS_REPORTS, car.gearInfo().hold)
    }

    @Test
    fun speedAboveZeroOverridesAtOnce() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.parked(300)
        assertEquals(park, car.decision())
        car.speed(6.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), car.monitor.decision.value)
        assertEquals(GearHoldCode.NOT_HELD_CONTRARY_EVIDENCE, car.gearInfo().hold)
        assertEquals(
            "Gear last reported Park",
            "Your car reports movement or restrictions.",
            car.gearInfo().sentence
        )
    }

    @Test
    fun theRestrictedFlagOverridesAtOnceToo() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(30)
        car.restricted(true)
        assertEquals(DrivingDecision.Driving(DrivingReason.CAR_RESTRICTS), car.monitor.decision.value)
    }

    @Test
    fun aCarSeenRepeatingItsGearIsPeriodicTheHoldStopsAndItLapsesAsBefore() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore())
        val car = Car(resolver, carKey = "p/q/1")
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(8) { car.gear(GearPosition.PARK) }
        // Park every second for 8 s: after the 4 s settling time, four regular repeats.
        val info = car.gearInfo()
        assertEquals(DeliveryMode.PERIODIC, info.mode)
        assertEquals(DeliverySource.LEARNED, info.source)
        assertEquals(LearnedDelivery.PERIODIC, resolver.learned("p/q/1"))
        assertEquals(LearnReason.PERIODIC_REPEATS, resolver.learnedBecause("p/q/1")?.reason)
        assertEquals(park, car.decision())

        // Then it goes silent although the link stays live: stale, as for any periodic car.
        car.clock.advance(2_000)
        car.monitor.onLinkAlive()
        assertEquals(park, car.decision())
        car.clock.advance(1)
        car.monitor.onLinkAlive()
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        assertEquals(GearHoldCode.NOT_HELD_PERIODIC, car.gearInfo().hold)
        car.live(120)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
    }

    @Test
    fun aKeylessCarLearnsPeriodicWithinTheSessionToo() {
        val car = Car(carKey = null)
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(8) { car.gear(GearPosition.PARK) }
        assertEquals(DeliveryMode.PERIODIC, car.gearInfo().mode)
    }

    @Test
    fun whatAnUnidentifiedCarLearnedIsFiledUnderItsKeyWhenItIsIdentified() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore())
        val car = Car(resolver, carKey = null)
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(8) { car.gear(GearPosition.PARK) }
        assertEquals(DeliveryMode.PERIODIC, car.gearInfo().mode)
        assertNull(resolver.learned("late/key/1"))
        car.monitor.identifyCar("late/key/1")
        assertEquals(LearnedDelivery.PERIODIC, resolver.learned("late/key/1"))
        assertEquals(DeliveryMode.PERIODIC, car.gearInfo().mode)
        // A new session forgets the unkeyed memory but the keyed record stays.
        car.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        car.monitor.identifyCar(null)
        assertEquals(DeliveryMode.UNDETERMINED, car.gearInfo().mode)
    }

    // ------------------------------------------------------------------ learning, remembering, not inheriting

    private fun learnOnChange(car: Car) {
        // Drive reported once, then quiet for 36 s with other traffic and a live link, then Park.
        car.connect()
        car.gear(GearPosition.DRIVE)
        car.speed(30.0)
        car.live(35) { car.speed(30.0) }
        car.live(1) { car.speed(0.0) } // stopped; Park is reported after the last movement
        car.gear(GearPosition.PARK)
        car.speed(0.0)
    }

    @Test
    fun silenceThenAChangeIsLearnedAsOnChangePersistedAndRestoredForThatCarOnly() {
        val path = folder.root.toPath().resolve("gear.json")
        val first = Car(GearDeliveryResolver(FileGearDeliveryStore.open(path)), carKey = "my/car/2024")
        assertEquals(DeliveryMode.UNDETERMINED, first.gearInfo().mode)
        learnOnChange(first)
        first.live(5) { first.speed(0.0) }
        val learned = first.gearInfo()
        assertEquals(DeliveryMode.ON_CHANGE, learned.mode)
        assertEquals(DeliverySource.LEARNED, learned.source)
        assertEquals(park, first.decision())
        assertEquals(LearnReason.ON_CHANGE_SILENCE, learned.learnedBecause?.reason)
        assertEquals(
            "It sent no gear for 36 s while other data kept coming, then a new gear.",
            learned.learnedSentence,
        )

        // A later session (a new process, a new monitor, the same file): known from the start.
        val later = Car(GearDeliveryResolver(FileGearDeliveryStore.open(path)), carKey = "my/car/2024")
        later.connect()
        later.gear(GearPosition.PARK)
        later.parked(60)
        assertEquals(
            GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.LEARNED),
            later.resolver.resolve("my/car/2024")
        )
        assertEquals(DeliverySource.LEARNED, later.gearInfo().source)
        assertEquals(park, later.decision())
        assertEquals(
            "Park reported 1 min ago, no movement since. This car sends its gear only when it changes.",
            later.gearInfo().sentence,
        )
        assertEquals(
            "This car sends its gear only when it changes. Learned from this car.",
            later.gearInfo().deliverySentence,
        )

        // Another car does not inherit it.
        val other = Car(GearDeliveryResolver(FileGearDeliveryStore.open(path)), carKey = "my/car/2025")
        assertEquals(DeliveryMode.UNDETERMINED, other.gearInfo().mode)
        assertEquals(DeliverySource.ASSUMED_UNDETERMINED, other.gearInfo().source)
    }

    @Test
    fun aChangeInsideTheFreshnessWindowOrOverADeadLinkTeachesNothing() {
        val quick = Car(carKey = "a/b/1")
        quick.connect()
        quick.gear(GearPosition.DRIVE)
        quick.live(1) { quick.speed(10.0) }
        quick.gear(GearPosition.PARK)
        assertNull(quick.resolver.learned("a/b/1"))

        val dead = Car(carKey = "a/b/2")
        dead.connect()
        dead.gear(GearPosition.DRIVE)
        dead.clock.advance(20_000) // nothing at all for 20 s
        dead.gear(GearPosition.PARK)
        assertNull(dead.resolver.learned("a/b/2"))
    }

    @Test
    fun aLinkGapInTheMiddleOfTheQuietTeachesNothing() {
        val car = Car(carKey = "a/b/3")
        car.connect()
        car.gear(GearPosition.DRIVE)
        car.live(4) { car.speed(20.0) }
        car.monitor.onLink(LinkEvent.LinkDown("s1"))
        car.clock.advance(500)
        car.connect("s1")
        car.live(5) { car.speed(20.0) }
        car.gear(GearPosition.PARK)
        assertNull(car.resolver.learned("a/b/3"))
    }

    // ------------------------------------------------------------------ settings and the built-in table

    @Test
    fun aPerCarPeriodicSettingForcesTheStrictBehaviour() {
        val resolver = GearDeliveryResolver(InMemoryGearDeliveryStore())
        resolver.setSetting("s/s/1", GearDeliverySetting.PERIODIC)
        val car = Car(resolver, carKey = "s/s/1")
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(1)
        assertEquals(park, car.decision())
        car.live(2)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        val info = car.gearInfo()
        assertEquals(DeliveryMode.PERIODIC, info.mode)
        assertEquals(DeliverySource.USER_SETTING, info.source)
        assertEquals("This car repeats its gear. Set by you.", info.deliverySentence)

        resolver.setSetting("s/s/1", GearDeliverySetting.ON_CHANGE)
        assertEquals("changing the setting takes effect at once", park, car.decision())
        assertEquals(DeliverySource.USER_SETTING, car.gearInfo().source)
    }

    @Test
    fun theBuiltInAccordIsOnChangeFromTheFirstReportAndPeriodicEvidenceStillWins() {
        val key = requireNotNull(CarKeys.of("Honda", "Accord", "2023"))
        val car = Car(carKey = key)
        car.connect()
        car.gear(GearPosition.PARK)
        car.parked(30)
        assertEquals(park, car.decision())
        assertEquals(
            GearDeliveryResolution(DeliveryMode.ON_CHANGE, DeliverySource.BUILT_IN),
            GearDeliveryResolution(car.gearInfo().mode, car.gearInfo().source)
        )
        assertEquals(
            "This car sends its gear only when it changes. Known for this model.",
            car.gearInfo().deliverySentence
        )

        // If this particular car turns out to repeat its gear, the strict rule applies, but not on thin evidence:
        // a first regular run is one confirmation against the table, a long one is the second.
        car.gear(GearPosition.PARK)
        car.live(8) { car.gear(GearPosition.PARK) }
        assertEquals(
            "one run of repeats is not enough against the table",
            DeliverySource.BUILT_IN,
            car.gearInfo().source
        )
        car.live(6) { car.gear(GearPosition.PARK) }
        assertEquals(DeliveryMode.PERIODIC, car.gearInfo().mode)
        assertEquals(DeliverySource.LEARNED, car.gearInfo().source)
        assertEquals(LearnedDelivery.ON_CHANGE, car.resolver.history(key).single().from)
    }

    @Test
    fun anExplicitProfileEntryIsAUserSetting() {
        val strict = Car(profile = VehicleProfile("strict").withPeriodicGear())
        assertEquals(DeliverySource.USER_SETTING, strict.gearInfo().source)
        strict.connect()
        strict.gear(GearPosition.PARK)
        strict.live(5)
        assertTrue(strict.decision().restricted)
    }

    // ------------------------------------------------------------------ every safeguard that was there stays

    @Test
    fun zeroSpeedMissingGearAndStaleDataStillNeverEstablishPark() {
        val noGear = Car()
        noGear.connect()
        noGear.speed(0.0)
        noGear.live(120) { noGear.speed(0.0) }
        assertEquals(DrivingDecision.Unknown(UnknownCause.ZERO_SPEED_ONLY), noGear.decision())

        val untrusted = Car()
        untrusted.connect()
        untrusted.gear(GearPosition.PARK, PHONE)
        untrusted.live(30)
        assertTrue("an untrusted Park is never held", untrusted.decision().restricted)

        val notReported = Car()
        notReported.connect()
        notReported.monitor.onSample(
            SignalSample(
                Signals.GEAR,
                SignalValue.Unknown(dev.quantumbagel.autobahn.vehicle.signals.UnknownReason.NOT_REPORTED),
                CAR,
                notReported.clock.nowMs()
            )
        )
        notReported.live(30)
        assertTrue(notReported.decision().restricted)
    }

    @Test
    fun aLinkGapOrANewSessionNeverInheritsAHeldReading() {
        val car = Car()
        car.connect("s1")
        car.gear(GearPosition.PARK)
        car.parked(120)
        assertEquals(park, car.decision())

        car.monitor.onLink(LinkEvent.LinkDown("s1"))
        assertEquals(DrivingDecision.Unknown(UnknownCause.LINK_LOST), car.decision())
        car.clock.advance(500)
        car.connect("s1")
        car.live(30)
        assertTrue("same session, but the car must say its gear again", car.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_LINK_INTERRUPTED, car.gearInfo().hold)

        car.gear(GearPosition.PARK)
        car.parked(30)
        assertEquals(park, car.decision())

        car.connect("s2")
        car.live(60)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), car.decision())
        assertNull(car.gearInfo().lastReport)
        car.gear(GearPosition.PARK)
        assertEquals(park, car.decision())
    }

    @Test
    fun aReleasedSurfaceIsOffTripAndNothingSurvivesIt() {
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(30)
        car.monitor.onLink(LinkEvent.SurfaceReleased("s1"))
        assertEquals(DrivingDecision.OffTrip, car.decision())
        assertEquals(GearHoldCode.NO_PARK_REPORT, car.gearInfo().hold)
        car.connect("s1")
        car.live(30)
        assertTrue(car.decision().restricted)
    }

    @Test
    fun identifyingTheCarLaterChangesTheResolutionNotAnyReading() {
        val key = requireNotNull(CarKeys.of("Honda", "Accord", "2023"))
        val car = Car()
        car.connect()
        car.gear(GearPosition.PARK)
        car.live(10)
        assertEquals(DeliverySource.ASSUMED_UNDETERMINED, car.gearInfo().source)
        car.monitor.identifyCar(key)
        assertEquals(key, car.monitor.car)
        assertEquals(DeliverySource.BUILT_IN, car.gearInfo().source)
        assertEquals(park, car.decision())
    }

    // ------------------------------------------------------------------ explanations are plain and stable

    @Test
    fun noGearSentenceContainsAnIdentifier() {
        val snake = Regex("[A-Za-z0-9]+_[A-Za-z0-9_]+")
        val constants = (DeliveryMode.entries.map { it.name } + DeliverySource.entries.map { it.name } +
                GearHoldCode.entries.map { it.name } + GearPosition.entries.map { it.name })
        var sentences = 0
        for (mode in DeliveryMode.entries) for (source in DeliverySource.entries) for (hold in GearHoldCode.entries) {
            val e = GearExplanation(mode, source, hold, GearPosition.PARK, 240_000)
            for (s in listOf(e.sentence, e.deliverySentence)) {
                sentences++
                assertTrue(s, s.first().isUpperCase() && s.endsWith("."))
                assertFalse(s, snake.containsMatchIn(s))
                constants.forEach { assertFalse("$it in $s", s.contains(it)) }
            }
        }
        assertEquals(DeliveryMode.entries.size * DeliverySource.entries.size * GearHoldCode.entries.size * 2, sentences)
        assertEquals("less than a second", GearExplanation.ageText(400))
        assertEquals("7 s", GearExplanation.ageText(7_000))
        assertEquals("4 min", GearExplanation.ageText(240_000))
        assertEquals("1 h 5 min", GearExplanation.ageText(3_900_000))
    }

    @Test
    fun theSentenceForAHeldParkNamesTheAgeTheModeAndTheLink() {
        val e = GearExplanation(
            DeliveryMode.ON_CHANGE,
            DeliverySource.BUILT_IN,
            GearHoldCode.HELD,
            GearPosition.PARK,
            240_000
        )
        assertEquals(
            "Park reported 4 min ago, no movement since. This car sends its gear only when it changes.",
            e.sentence,
        )
        assertEquals("on_change", e.modeCode)
        assertEquals("built_in", e.sourceCode)
        assertEquals("held", e.holdCode)
    }

    // ------------------------------------------------------------------ automations

    private class Auto(carBuilder: Car) {
        val car = carBuilder
        val executor = RecordingActionExecutor()
        val ledger = InMemoryRunLedger()
        val engine = AutomationEngine(SignalRegistry.standard(), car.monitor, ledger, executor, car.clock)

        init {
            engine.propose(parkRule())
            check(engine.approve("on-park", engine.preview("on-park")!!.fingerprint) is RuleChange.Changed)
        }

        suspend fun run(seconds: Int, each: (Int) -> Unit = {}) {
            repeat(seconds * 4) {
                car.clock.advance(250)
                if (it % 4 == 3) car.monitor.onLinkAlive()
                each(it)
                engine.tick()
            }
        }
    }

    @Test
    fun becameParkedFiresOnceForARealDriveToParkTransitionOfAnOnChangeCar() = runTest {
        val auto = Auto(Car(carKey = "honda/accord/2023"))
        val car = auto.car
        car.connect()
        car.gear(GearPosition.DRIVE)
        car.speed(40.0)
        auto.run(6) { if (it % 4 == 0) car.speed(40.0) }
        assertEquals(0, auto.executor.calls.size)

        car.speed(0.0)
        car.gear(GearPosition.PARK) // reported once, when it changes
        auto.run(2) { if (it % 4 == 3) car.speed(0.0) }
        assertEquals("verified Park, held for the dwell", 1, auto.executor.calls.size)

        auto.run(120) { if (it % 4 == 3) car.speed(0.0) }
        assertEquals(park, car.decision())
        assertEquals("a held Park is not a new parking event", 1, auto.executor.calls.size)
    }

    @Test
    fun connectingToAnAlreadyParkedOnChangeCarIsNotAParkingEvent() = runTest {
        val auto = Auto(Car(carKey = "honda/accord/2023"))
        val car = auto.car
        car.connect()
        car.gear(GearPosition.PARK)
        auto.run(120) { if (it % 4 == 3) car.speed(0.0) }
        assertEquals(park, car.decision())
        assertEquals(0, auto.executor.calls.size)
    }

    @Test
    fun aHeldParkThatLapsAndComesBackDoesNotFireWithoutDrivingInBetween() = runTest {
        val auto = Auto(Car())
        val car = auto.car
        car.connect()
        car.gear(GearPosition.DRIVE)
        car.speed(30.0)
        auto.run(3) { if (it % 4 == 0) car.speed(30.0) }
        car.speed(0.0)
        car.gear(GearPosition.PARK)
        auto.run(3)
        assertEquals(1, auto.executor.calls.size)
        car.clock.advance(5_000) // link silent: Park lapses
        auto.car.monitor.onLinkAlive()
        auto.run(10)
        assertEquals(1, auto.executor.calls.size)
    }
}
