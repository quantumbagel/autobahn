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
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import dev.quantumbagel.autobahn.vehicle.time.ManualClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The real monitor, policy and automation engine on a manual clock; times are milliseconds since the start. */
internal class ParkHarness(
    key: String? = "park/car/1",
    val resolver: GearDeliveryResolver = GearDeliveryResolver(InMemoryGearDeliveryStore(), BuiltInCars.NONE),
) {
    val registry = SignalRegistry.standard()
    val clock = ManualClock(BASE)
    val monitor = DrivingMonitor(SignalStore(registry, clock), clock, carKey = key, gearDelivery = resolver)
    val recorder = RecordingActionExecutor()
    val engine = AutomationEngine(registry, monitor, InMemoryRunLedger(), recorder, clock)

    /** The hold code at every step of the last [run]. */
    val holds = LinkedHashMap<Long, GearHoldCode>()

    /** Now, in ms since the start. */
    val t: Long get() = clock.nowMs() - BASE

    fun at(ms: Long) = clock.set(BASE + ms)

    fun up(session: String = "s1", provided: Set<VehicleSensor>? = setOf(VehicleSensor.GEAR, VehicleSensor.SPEED)) {
        monitor.onLink(LinkEvent.LinkUp(session))
        provided?.let { monitor.onSensorChannelOpened(it) }
    }

    fun installParkRule() {
        check(engine.propose(parkRule()) is RuleChange.Changed)
        check(engine.approve("on-park", engine.preview("on-park")!!.fingerprint) is RuleChange.Changed)
    }

    fun gear(p: GearPosition, at: Long = t, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(p), source, BASE + at))

    fun gearNotReported(at: Long = t, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Unknown(UnknownReason.NOT_REPORTED), source, BASE + at))

    fun speed(kmh: Double, at: Long = t, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), source, BASE + at))

    fun restricted(on: Boolean, at: Long = t, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(Signals.DRIVING_RESTRICTED, SignalValue.Flag(on), source, BASE + at))

    fun night(on: Boolean, at: Long = t) =
        monitor.onSample(SignalSample(Signals.NIGHT, SignalValue.Flag(on), CAR, BASE + at))

    fun brake(on: Boolean, at: Long = t, source: SignalSource = CAR) =
        monitor.onSample(SignalSample(Signals.PARKING_BRAKE, SignalValue.Flag(on), source, BASE + at))

    fun alive(at: Long = t) = monitor.onLinkAlive(BASE + at)

    fun decision(): DrivingDecision = monitor.recheck().decision
    fun gearView(): GearExplanation = monitor.view().gear

    /**
     * Advances in 250 ms steps from now to [untilMs]: at each step [each] runs (feed the car's readings there), the link
     * is reported alive every [aliveEveryMs] (null: never), and the engine ticks. Returns the decision at every step.
     */
    suspend fun run(untilMs: Long, aliveEveryMs: Long? = 500, each: (Long) -> Unit = {}): Map<Long, DrivingDecision> {
        val trace = LinkedHashMap<Long, DrivingDecision>()
        var step = t
        while (step <= untilMs) {
            at(step)
            each(step)
            if (aliveEveryMs != null && step % aliveEveryMs == 0L) alive()
            trace[step] = engine.tick().step.decision
            holds[step] = gearView().hold
            step += 250
        }
        return trace
    }

    companion object {
        const val BASE = 1_000_000L
        const val W = GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS
        val PARK = DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK)
    }
}

/**
 * The P0 defect (an old held Park came back once the movement that contradicted it aged out, and lasted as long as
 * the link answered pings) and the eight invariants that answer it, on the real monitor, policy and engine.
 */
class ParkInvalidationTest {
    private val park = ParkHarness.PARK
    private val w = ParkHarness.W

    private fun Map<Long, DrivingDecision>.lastParkAt(): Long? = filterValues { it == park }.keys.maxOrNull()

    // ------------------------------------------------------------------ the reproduction

    @Test
    fun reproduction_movementThatAgesOutNeverResurrectsTheParkItContradicted() = runTest {
        val h = ParkHarness()
        h.installParkRule()
        h.up() // link up, sensor channel opened with gear and speed
        h.gear(GearPosition.PARK) // t = 0
        val trace = h.run(606_000) { t -> if (t == 4_000L) h.speed(8.0) }

        for (t in 4_000L..6_000L step 250) {
            assertEquals("t=$t", DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), trace[t])
            assertEquals("t=$t", GearHoldCode.NOT_HELD_CONTRARY_EVIDENCE, h.holds[t])
        }
        for (t in listOf(7_000L, 8_000L, 606_000L)) {
            assertTrue("t=$t: ${trace[t]}", trace[t] != park)
            assertEquals("t=$t", GearHoldCode.NOT_HELD_MOVED_SINCE_PARK, h.holds[t])
        }
        assertTrue(trace.filterKeys { it > 4_000 }.values.none { it == park })
        assertTrue("the Park-only open_app never ran: ${h.recorder.calls}", h.recorder.calls.isEmpty())
        assertEquals(
            "Your car moved after it reported Park.",
            h.gearView().sentence,
        )
    }

    // ------------------------------------------------------------------ the invariants, by name

    @Test
    fun invariant1_positiveMovementFromAnySourceInvalidatesAnEarlierHeldPark() = runTest {
        data class Evidence(val name: String, val feed: ParkHarness.() -> Unit, val code: GearHoldCode)

        val noPark = GearHoldCode.NO_PARK_REPORT // a newer gear of another value is the newest gear report
        val moved = GearHoldCode.NOT_HELD_MOVED_SINCE_PARK
        val evidence = buildList {
            for (src in listOf(CAR, PHONE)) {
                add(Evidence("speed 3 from ${src.provider}", { speed(3.0, source = src) }, moved))
                add(Evidence("restricted from ${src.provider}", { restricted(true, source = src) }, moved))
                GearPosition.entries.filter { it != GearPosition.PARK }.forEach { g ->
                    add(Evidence("gear $g from ${src.provider}", { gear(g, source = src) }, noPark))
                }
            }
        }
        for (e in evidence) {
            val h = ParkHarness()
            h.up()
            h.gear(GearPosition.PARK)
            val trace = h.run(60_000) { t ->
                if (t % 1_000 == 0L && t != 20_000L) h.speed(0.0) // a parked car sending speed 0 at 1 Hz
                if (t == 20_000L) e.feed(h)
            }
            assertEquals(e.name, park, trace[19_750])
            assertTrue("${e.name}: ${trace.lastParkAt()}", trace.lastParkAt()!! < 20_000)
            assertEquals(e.name, e.code, h.holds[60_000])
        }
    }


    @Test
    fun invariant2_theExpiryOfMovementEvidenceNeverRestoresAnInvalidatedPark() = runTest {
        // A Park report that is itself still fresh does not survive movement received after it, even once a newer
        // reading from the same sensor has replaced that movement in the store.
        val fresh = ParkHarness()
        fresh.up()
        fresh.gear(GearPosition.PARK, at = 0)
        fresh.at(500)
        fresh.speed(4.0)
        fresh.at(700)
        fresh.speed(0.0) // replaces the 4 km/h: no fresh contrary evidence is left
        fresh.at(1_000)
        fresh.alive()
        assertEquals(
            "the Park report is 1 s old and fresh, but older than the movement",
            DrivingDecision.Unknown(UnknownCause.ZERO_SPEED_ONLY),
            fresh.decision(),
        )
        assertEquals(GearHoldCode.NOT_HELD_MOVED_SINCE_PARK, fresh.gearView().hold)
        fresh.at(2_600)
        fresh.alive()
        assertTrue(fresh.decision().restricted)
        assertEquals(GearHoldCode.NOT_HELD_MOVED_SINCE_PARK, fresh.gearView().hold)

        // Park and movement in the same batch (one receipt time): never Park, then or later.
        val batch = ParkHarness()
        batch.up()
        val trace = batch.run(30_000) { t ->
            if (t == 0L) {
                batch.gear(GearPosition.PARK)
                batch.speed(5.0)
            } else if (t % 1_000 == 0L) {
                batch.speed(0.0)
            }
        }
        assertTrue(trace.values.none { it == park })
        assertEquals(GearHoldCode.NOT_HELD_MOVED_SINCE_PARK, batch.holds[30_000])
    }

    @Test
    fun invariant3_onlyANewTrustedParkReportReceivedAfterTheMovementRestoresPark() {
        val h = ParkHarness()
        h.up()
        h.gear(GearPosition.PARK, at = 0)
        h.at(1_000)
        h.speed(9.0)
        h.at(1_200)
        h.speed(0.0) // replaces the 9 km/h in the store
        h.at(1_500)
        h.alive()
        assertTrue(h.decision().restricted)

        h.gear(GearPosition.PARK, source = PHONE)
        assertTrue("an untrusted Park proves nothing", h.decision().restricted)
        h.gear(GearPosition.PARK, at = 1_000)
        assertTrue("received with the movement, processed late: not after it", h.decision().restricted)
        h.gear(GearPosition.PARK, at = 900)
        assertTrue("received before the movement, processed late", h.decision().restricted)
        h.gear(GearPosition.PARK, at = 1_001)
        assertEquals("received after the movement: Park again", park, h.decision())

        // The parking-brake path follows the same rule: its brake and zero speed must be newer than the movement.
        val b = ParkHarness()
        b.up()
        b.gearNotReported(); b.brake(true); b.speed(0.0)
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED), b.decision())
        b.at(300)
        b.speed(2.0)
        b.at(400)
        b.speed(0.0)
        b.at(1_000)
        b.gearNotReported()
        assertTrue("the brake (still fresh) was reported before the movement", b.decision().restricted)
        b.brake(true)
        assertEquals(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED), b.decision())
    }

    @Test
    fun invariant4_keepalivesNeverStandInForMovementReadings() = runTest {
        val h = ParkHarness()
        h.up()
        h.gear(GearPosition.PARK)
        h.speed(0.0)
        val trace = h.run(600_000, aliveEveryMs = 250) // pings and acknowledgements, four a second, nothing else
        assertEquals(w, trace.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, h.holds[600_000])
        assertTrue(h.decision().restricted)
    }

    @Test
    fun invariant5_aFailedOrSilentlyStalledMovementChannelRestrictsWithinTheLimit() = runTest {
        val stalled = ParkHarness()
        stalled.up()
        stalled.gear(GearPosition.PARK)
        val trace = stalled.run(300_000) { t -> if (t <= 60_000 && t % 1_000 == 0L) stalled.speed(0.0) }
        assertEquals("the last speed at 60 s, then the limit", 60_000 + w, trace.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, stalled.holds[300_000])

        val failed = ParkHarness()
        failed.up()
        failed.gear(GearPosition.PARK)
        val trace2 = failed.run(60_000) { t ->
            if (t % 1_000 == 0L && t < 30_000) failed.speed(0.0)
            if (t == 30_000L) failed.monitor.onSensorAvailability(VehicleSensor.SPEED, false)
        }
        assertEquals("a reported failure restricts at once", 29_750L, trace2.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_LOST, failed.holds[60_000])
    }

    @Test
    fun invariant6_unrelatedSensorTrafficDoesNotExtendStaleMovementEvidence() = runTest {
        val h = ParkHarness()
        h.up(provided = setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.PARKING_BRAKE))
        h.gear(GearPosition.PARK)
        val trace = h.run(120_000) { t ->
            if (t <= 30_000 && t % 1_000 == 0L) h.speed(0.0)
            if (t % 500 == 0L) {
                h.night(true)
                h.brake(true)
                h.monitor.onCarDataAlive(ParkHarness.BASE + t)
                h.speed(0.0, source = PHONE) // untrusted: not the car's sensor channel
                h.monitor.onSample(
                    SignalSample(
                        Signals.SPEED,
                        SignalValue.Unknown(UnknownReason.NOT_REPORTED),
                        CAR,
                        ParkHarness.BASE + t
                    ),
                )
            }
        }
        assertEquals(30_000 + w, trace.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, h.holds[120_000])

        // A new gear report is new Park evidence: it holds for the limit from its own receipt.
        val g = ParkHarness()
        g.up()
        val trace2 = g.run(115_000) { t -> if (t % 30_000 == 0L) g.gear(GearPosition.PARK) }
        assertEquals("Park re-reported every 30 s, each good for 10 s", 90_000 + w, trace2.lastParkAt())
        assertEquals(park, trace2[60_000 + w])
        assertTrue(trace2[60_000 + w + 250]!!.restricted)
    }

    @Test
    fun invariant7_reconnectingNeverResurrectsEarlierParkEvidence() {
        for (sameSession in listOf(true, false)) {
            val label = if (sameSession) "same session id" else "new session"
            // A held Park before the drop.
            val held = ParkHarness()
            held.up("s1")
            held.gear(GearPosition.PARK)
            held.speed(0.0)
            held.at(5_000); held.alive(); held.speed(0.0)
            assertEquals(park, held.decision())
            held.monitor.onLink(LinkEvent.LinkDown("s1"))
            held.at(5_400)
            held.up(if (sameSession) "s1" else "s2")
            held.alive(); held.speed(0.0)
            assertTrue(label, held.decision().restricted)

            // A Park report still fresh (under 2 s) when the link comes back.
            val fresh = ParkHarness()
            fresh.up("s1")
            fresh.speed(0.0)
            fresh.at(1_000)
            fresh.gear(GearPosition.PARK)
            fresh.monitor.onLink(LinkEvent.LinkDown("s1"))
            fresh.at(1_300)
            fresh.up(if (sameSession) "s1" else "s2")
            fresh.alive()
            fresh.speed(0.0)
            assertTrue("$label: received in the earlier connection", fresh.decision().restricted)
            // ... and one processed only after the reconnect, with its earlier receipt time, counts no more.
            fresh.gear(GearPosition.PARK, at = 1_200)
            assertTrue(label, fresh.decision().restricted)
            fresh.gear(GearPosition.PARK)
            assertEquals("$label: a report in this connection", park, fresh.decision())

            // Movement in the earlier connection keeps an earlier Park invalid.
            val moved = ParkHarness()
            moved.up("s1")
            moved.gear(GearPosition.PARK, at = 0)
            moved.at(100)
            moved.speed(6.0, source = PHONE)
            moved.at(300)
            moved.speed(0.0, source = PHONE)
            moved.monitor.onLink(LinkEvent.LinkDown("s1"))
            moved.at(400)
            moved.up(if (sameSession) "s1" else "s2")
            moved.alive()
            assertTrue(label, moved.decision().restricted)
        }
    }

    @Test
    fun invariant8_aSensorOutageNeverCreatesAParkingTransitionOrRunsAParkOnlyAutomation() = runTest {
        for (outage in listOf("silent", "channel lost", "movement sensors failed")) {
            val h = ParkHarness()
            h.installParkRule()
            h.up(provided = setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS))
            h.gear(GearPosition.PARK)
            val trace = h.run(600_000) { t ->
                when {
                    t == 3_000L -> h.gear(GearPosition.DRIVE)
                    t in 3_000..20_000 && t % 1_000 == 0L -> h.speed(40.0)
                    t == 20_000L + 250 && outage == "channel lost" -> h.monitor.onSensorChannelLost()
                    t == 20_000L + 250 && outage == "movement sensors failed" -> {
                        h.monitor.onSensorAvailability(VehicleSensor.SPEED, false)
                        h.monitor.onSensorAvailability(VehicleSensor.DRIVING_STATUS, false)
                    }
                }
            }
            assertTrue(outage, trace.filterKeys { it >= 3_000 }.values.none { it == park })
            assertTrue("$outage: ${h.recorder.calls}", h.recorder.calls.isEmpty())
        }
    }

    // ------------------------------------------------------------------ the matrix

    private enum class GearIn { PARK, DRIVE, NONE, NOT_REPORTED }
    private enum class SpeedIn { ZERO, MOVING, NONE, STALE }
    private enum class FlagIn { ON, OFF, NONE }
    private enum class Sensors { NOT_DECLARED, DECLARED, FAILED }

    /** One input with a fixed receipt time (ms since the start), applied to a harness. */
    private class In(val at: Long, val apply: ParkHarness.() -> Unit)

    /**
     * Connected at 0, Park reported at 0 by the car, the link heard every 0.5 s, then the final batch at [END]. The speed
     * history is speed 0 every second (ZERO and MOVING up to the end, STALE stopping 15 s before it, NONE never); FAILED
     * reports both movement sensors unavailable 20 s before the end, the history stopping before that.
     */
    private fun inputs(g: GearIn, s: SpeedIn, f: FlagIn, sensors: Sensors, src: SignalSource): List<In> = buildList {
        add(In(0) { gear(GearPosition.PARK, at = 0) })
        if (sensors != Sensors.NOT_DECLARED) {
            add(In(0) {
                monitor.onSensorChannelOpened(
                    setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS), ParkHarness.BASE,
                )
            })
        }
        val historyEnd = when {
            s == SpeedIn.NONE -> -1L
            sensors == Sensors.FAILED -> END - 21_000
            s == SpeedIn.STALE -> END - 15_000
            else -> END - 1_000
        }
        for (k in 0..historyEnd step 1_000) add(In(k) { speed(0.0, at = k) })
        for (k in 0..END step 500) add(In(k) { alive(k) })
        if (sensors == Sensors.FAILED) {
            add(In(END - 20_000) {
                monitor.onSensorAvailability(VehicleSensor.SPEED, false, ParkHarness.BASE + END - 20_000)
                monitor.onSensorAvailability(VehicleSensor.DRIVING_STATUS, false, ParkHarness.BASE + END - 20_000)
            })
        }
        when (g) {
            GearIn.PARK -> add(In(END) { gear(GearPosition.PARK, at = END, source = src) })
            GearIn.DRIVE -> add(In(END) { gear(GearPosition.DRIVE, at = END, source = src) })
            GearIn.NOT_REPORTED -> add(In(END) { gearNotReported(at = END, source = src) })
            GearIn.NONE -> Unit
        }
        when (s) {
            SpeedIn.ZERO -> add(In(END) { speed(0.0, at = END, source = src) })
            SpeedIn.MOVING -> add(In(END) { speed(8.0, at = END, source = src) })
            else -> Unit
        }
        when (f) {
            FlagIn.ON -> add(In(END) { restricted(true, at = END, source = src) })
            FlagIn.OFF -> add(In(END) { restricted(false, at = END, source = src) })
            FlagIn.NONE -> Unit
        }
    }

    /** The specification, written independently of the code: what the decision at [END] must be (null: some Unknown). */
    private fun expected(g: GearIn, s: SpeedIn, f: FlagIn, sensors: Sensors, trusted: Boolean): DrivingDecision? =
        when {
            s == SpeedIn.MOVING -> DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)
            f == FlagIn.ON -> DrivingDecision.Driving(DrivingReason.CAR_RESTRICTS)
            g == GearIn.DRIVE -> DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK)
            // A fresh trusted Park report, received after everything else.
            g == GearIn.PARK && trusted -> park
            // The Park report at 0 is held only while the car kept sending speed (no gap over 10 s) and nothing newer
            // replaced it; an untrusted Park or a "not reported" is a newer gear report.
            g == GearIn.NONE && s == SpeedIn.ZERO && sensors != Sensors.FAILED -> park
            else -> null
        }

    private fun play(inputs: List<In>, order: List<In>): DrivingDecision {
        val h = ParkHarness()
        h.monitor.onLink(LinkEvent.LinkUp("s1"), ParkHarness.BASE)
        if (order === inputs) {
            // In receipt order, each processed when it is received.
            for (i in inputs.sortedBy { it.at }) {
                h.at(i.at); i.apply(h)
            }
        } else {
            // Delayed: everything processed at the end, in this order, with the receipt times it was received at.
            h.at(END)
            order.forEach { it.apply(h) }
        }
        h.at(END)
        return h.decision()
    }

    @Test
    fun theMatrix_everyCombinationMatchesTheSpecificationInAnyProcessingOrder() {
        val rnd = Random(7)
        var cells = 0
        for (g in GearIn.entries) for (s in SpeedIn.entries) for (f in FlagIn.entries) for (sensors in Sensors.entries)
            for (src in listOf(CAR, PHONE)) {
                val all = inputs(g, s, f, sensors, src)
                val label = "gear $g, speed $s, flag $f, sensors $sensors, from ${src.provider}"
                val want = expected(g, s, f, sensors, src.trusted)
                val inOrder = play(all, all)
                if (want == null) assertTrue("$label: $inOrder", inOrder is DrivingDecision.Unknown)
                else assertEquals(label, want, inOrder)
                repeat(3) {
                    assertEquals("$label, shuffled", inOrder, play(all, all.shuffled(rnd)))
                }
                cells++
            }
        assertEquals(4 * 4 * 3 * 3 * 2, cells)
    }

    // ------------------------------------------------------------------ residual risks 1, 3 and 13: the bound

    @Test
    fun residualRisk1_aSilentlyStalledChannelHoldsAWrongParkAtMostTheLimitAfterTheLastMovementReading() = runTest {
        val h = ParkHarness()
        h.up()
        h.gear(GearPosition.PARK)
        // speed 0 every second until 60 s, then only ping answers and video acknowledgements; the car drives at 60 s
        val trace = h.run(660_000) { t -> if (t <= 60_000 && t % 1_000 == 0L) h.speed(0.0) }
        assertEquals("wrong Park for at most 10 s after the last reading", 60_000 + w, trace.lastParkAt())
    }

    @Test
    fun residualRisk3_otherTrafficWhileSpeedAndStatusStallHoldsAWrongParkAtMostTheLimit() = runTest {
        val h = ParkHarness()
        h.up(provided = setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS))
        h.gear(GearPosition.PARK)
        h.speed(0.0)
        h.restricted(false)
        // night-mode batches every second; speed and status never change again; the car drives
        val trace = h.run(300_000) { t ->
            if (t % 1_000 == 0L) {
                h.night(t % 2_000 == 0L)
                h.monitor.onCarDataAlive(ParkHarness.BASE + t)
            }
        }
        assertEquals(w, trace.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, h.holds[300_000])
    }

    @Test
    fun residualRisk13_oneSensorFailedTheOtherOnlyDeclaredHoldsAWrongParkAtMostTheLimit() = runTest {
        val h = ParkHarness()
        h.up(provided = setOf(VehicleSensor.GEAR, VehicleSensor.SPEED, VehicleSensor.DRIVING_STATUS))
        h.gear(GearPosition.PARK)
        // speed 0 every second, speed fails at 10 s, driving status is declared but never sends; the car drives at 60 s
        val trace = h.run(120_000) { t ->
            if (t < 10_000 && t % 1_000 == 0L) h.speed(0.0)
            if (t == 10_000L) h.monitor.onSensorAvailability(VehicleSensor.SPEED, false)
        }
        assertEquals("the last speed at 9 s, then the limit", 9_000 + w, trace.lastParkAt())
        assertTrue(h.gearView().movementObservable)
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, h.holds[120_000])
    }

    // ------------------------------------------------------------------ on-change cars keep working

    @Test
    fun onChange_parkReportedOnceAndSpeedZeroAtOneHertzIsHeldForTenMinutes() = runTest {
        val h =
            ParkHarness(key = requireNotNull(CarKeys.of("Honda", "Accord", "2023")), resolver = GearDeliveryResolver())
        h.installParkRule()
        h.up()
        h.gear(GearPosition.PARK)
        val trace = h.run(600_000) { t -> if (t % 1_000 == 0L) h.speed(0.0) }
        assertTrue(trace.values.all { it == park })
        assertEquals(GearHoldCode.HELD, h.holds[600_000])
        assertEquals(DeliverySource.BUILT_IN, h.gearView().source)
        assertTrue("connecting parked is not a parking event", h.recorder.calls.isEmpty())
    }

    @Test
    fun onChange_aQuietParkedCarLapsesAtTheLimitAndOnlyANewParkReportOrProofItStayedObservableRestoresIt() = runTest {
        val h = ParkHarness()
        h.up()
        h.gear(GearPosition.PARK)
        h.speed(0.0)
        val quiet = h.run(30_000)
        assertEquals("speed once, then quiet: held for the limit", w, quiet.lastParkAt())
        assertEquals(GearHoldCode.NOT_HELD_MOVEMENT_DATA_STALE, h.holds[30_000])

        // Speed resumes: not enough, the car was not observable from 0 s to 30 s.
        val resumed = h.run(40_000) { t -> if (t % 1_000 == 0L) h.speed(0.0) }
        assertTrue(resumed.values.none { it == park })
        assertEquals(GearHoldCode.NOT_HELD_GEAR_NOT_REESTABLISHED, h.holds[40_000])

        // A new Park report restores it, and it is held from then on.
        val again = h.run(100_000) { t ->
            if (t == 40_000L) h.gear(GearPosition.PARK)
            if (t % 1_000 == 0L) h.speed(0.0)
        }
        assertTrue(again.values.all { it == park })
        assertEquals(GearHoldCode.HELD, h.holds[100_000])

        // Readings that were received in time but processed late prove the car stayed observable: held.
        val late = ParkHarness()
        late.up()
        late.gear(GearPosition.PARK)
        late.speed(0.0)
        late.at(15_000)
        late.alive()
        assertTrue(late.decision().restricted)
        for (k in 5_000L..15_000L step 5_000) late.speed(0.0, at = k)
        assertEquals(park, late.decision())
    }

    // ------------------------------------------------------------------ the automation engine

    @Test
    fun engine_driveLightGapParkRepeatedPark_onlyTheRealTransitionFiresAndOnce() = runTest {
        val h = ParkHarness()
        h.installParkRule()
        h.up()
        h.gear(GearPosition.PARK) // connected while parked
        val trace = h.run(200_000) { t ->
            val second = t % 1_000 == 0L
            when {
                t == 5_000L -> h.gear(GearPosition.DRIVE) // reported once, when it changes
                t in 5_000L..40_000L && second -> h.speed(30.0) // driving
                t in 41_000L..60_000L && second -> h.speed(0.0) // a stop at a light: speed 0 only
                t in 61_000L..90_000L -> Unit // a sensor gap: nothing but the link
                t in 91_000L..99_000L && second -> h.speed(0.0)
                t == 100_000L -> h.gear(GearPosition.PARK) // the real Park
                t > 100_000L && second -> {
                    h.speed(0.0)
                    if (t % 10_000 == 0L) h.gear(GearPosition.PARK) // repeated Park samples
                }
            }
        }
        assertTrue(
            "no Park from the drive until the real one",
            trace.filterKeys { it in 5_000L until 100_000L }.values.none { it == park })
        assertEquals(1, h.recorder.calls.size)
        assertTrue(h.recorder.calls.single().context.atMs - ParkHarness.BASE >= 101_000)
        assertEquals(park, trace[200_000])
    }

    @Test
    fun engine_aSensorOutageWhileDrivingThenSilenceFiresNothing() = runTest {
        val h = ParkHarness()
        h.installParkRule()
        h.up()
        val trace = h.run(600_000) { t ->
            if (t == 0L) h.gear(GearPosition.DRIVE)
            if (t <= 30_000 && t % 1_000 == 0L) h.speed(50.0)
        }
        assertTrue(trace.values.none { it == park })
        assertTrue(h.recorder.calls.isEmpty())
        assertFalse(h.decision() == park)
    }
}

private const val END = 60_000L
