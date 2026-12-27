// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
import dev.quantumbagel.autobahn.vehicle.Rig
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Park decision table of [DrivingPolicy], one row at a time. */
class DrivingPolicyTest {
    private val rig = Rig().also { it.connect() }

    private fun park(basis: ParkBasis) = DrivingDecision.VerifiedPark(basis)

    // ------------------------------------------------------------------ the link

    @Test
    fun withNoCarSessionItIsOffTripWhateverTheSignalsSay() {
        val local = Rig()
        local.gear(GearPosition.DRIVE)
        local.speed(90.0)
        assertEquals(DrivingDecision.OffTrip, local.decision())
        assertFalse(local.decision().restricted)
    }

    // ------------------------------------------------------------------ rows 4-7: evidence

    @Test
    fun aTrustedGearOfParkIsVerifiedPark() {
        rig.gear(GearPosition.PARK)
        assertEquals(park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
        assertFalse(rig.decision().restricted)
    }

    @Test
    fun gearParkNeedsNoSpeedReadingAtAll() {
        rig.gear(GearPosition.PARK)
        assertEquals(park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
        rig.advance(1_500)
        rig.gear(GearPosition.PARK)
        assertEquals(park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
    }

    @Test
    fun speedAboveZeroIsDrivingEvenFromAnUntrustedSourceAndEvenInPark() {
        rig.gear(GearPosition.PARK)
        rig.speed(0.1, PHONE)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.decision())
    }

    @Test
    fun theHeadUnitsRestrictionFlagBeatsPark() {
        rig.gear(GearPosition.PARK)
        rig.restricted(true)
        assertEquals(DrivingDecision.Driving(DrivingReason.CAR_RESTRICTS), rig.decision())
        rig.restricted(false)
        assertEquals(
            "the Park report is no newer than the restriction: it needs reporting again",
            DrivingDecision.Unknown(UnknownCause.NO_TRUSTED_PARK_EVIDENCE),
            rig.decision(),
        )
        rig.advance(1)
        rig.gear(GearPosition.PARK)
        assertEquals(park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
    }

    @Test
    fun anyGearButParkIsDrivingEvenWhenSpeedIsZero() {
        GearPosition.entries.filter { it != GearPosition.PARK }.forEach { gear ->
            val r = Rig().also { it.connect() }
            r.gear(gear)
            r.speed(0.0)
            r.brake(true)
            assertEquals("$gear", DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK), r.decision())
        }
    }

    @Test
    fun anUntrustedGearOtherThanParkStillCountsAgainstPark() {
        rig.gear(GearPosition.PARK)
        rig.gear(GearPosition.DRIVE, PHONE)
        assertEquals(DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK), rig.decision())
    }

    @Test
    fun anUntrustedParkNeverEstablishesPark() {
        rig.gear(GearPosition.PARK, PHONE)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_TRUSTED_PARK_EVIDENCE), rig.decision())
        assertTrue(rig.decision().restricted)
    }

    // ------------------------------------------------------------------ rows 8-11: no gear, no proof

    @Test
    fun aCarThatReportsNoGearIsParkedOnlyWithTheBrakeOnAndFreshZeroSpeed() {
        rig.gearNotReported()
        rig.brake(true)
        rig.speed(0.0)
        assertEquals(park(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED), rig.decision())
    }

    @Test
    fun brakeAndZeroSpeedAreNotEnoughWhenTheGearIsMerelyMissing() {
        rig.brake(true)
        rig.speed(0.0)
        assertEquals(DrivingDecision.Unknown(UnknownCause.ZERO_SPEED_ONLY), rig.decision())
    }

    @Test
    fun noGearNeedsTheBrakeAndTheSpeedBothFreshTrustedAndZero() {
        // brake off
        rig.gearNotReported(); rig.brake(false); rig.speed(0.0)
        assertTrue(rig.decision() is DrivingDecision.Unknown)
        // brake on but speed untrusted
        val a = Rig().also { it.connect() }
        a.gearNotReported(); a.brake(true); a.speed(0.0, PHONE)
        assertTrue(a.decision() is DrivingDecision.Unknown)
        // brake untrusted
        val b = Rig().also { it.connect() }
        b.gearNotReported(); b.brake(true, PHONE); b.speed(0.0)
        assertTrue(b.decision() is DrivingDecision.Unknown)
        // speed missing
        val c = Rig().also { it.connect() }
        c.gearNotReported(); c.brake(true)
        assertTrue(c.decision() is DrivingDecision.Unknown)
        // gear "not reported" says the car sends none; it is not itself positive evidence
        val d = Rig().also { it.connect() }
        d.gearNotReported()
        assertTrue(d.decision() is DrivingDecision.Unknown)
        // gear "not reported" by an untrusted source proves nothing
        val e = Rig().also { it.connect() }
        e.gearNotReported(PHONE); e.brake(true); e.speed(0.0)
        assertTrue(e.decision() is DrivingDecision.Unknown)
    }

    @Test
    fun movingBeatsTheBrakePath() {
        rig.gearNotReported()
        rig.brake(true)
        rig.speed(3.0)
        assertEquals(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO), rig.decision())
    }

    @Test
    fun zeroSpeedAloneIsStoppedNotParked() {
        rig.speed(0.0)
        assertEquals(DrivingDecision.Unknown(UnknownCause.ZERO_SPEED_ONLY), rig.decision())
        assertTrue(rig.decision().restricted)
    }

    // ------------------------------------------------------------------ the earlier project's assumed Park

    /**
     * The earlier project decided a connected car that had sent neither a gear nor any motion was parked ("assumed at
     * connect"), because some cars send their gear only on change. That is not evidence of Park, and it is the
     * hole the release boundary closes.
     */
    @Test
    fun regressionAConnectedCarThatSentNeitherGearNorMotionIsNotAssumedParked() {
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), rig.decision())
        assertTrue(rig.decision().restricted)
        rig.advance(60_000)
        assertEquals(
            "a minute of silence does not turn into Park either",
            DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA),
            rig.decision()
        )
    }

    @Test
    fun missingGearStaleDataAndZeroSpeedAloneOrTogetherNeverEstablishPark() {
        data class Setup(val name: String, val apply: (Rig) -> Unit)

        val speeds = listOf(
            Setup("no speed") {},
            Setup("fresh zero speed") { it.speed(0.0) },
        )
        val gears = listOf(
            Setup("no gear") {},
            Setup("stale Park") { it.gear(GearPosition.PARK); it.advance(3_000) },
            Setup("stale not-reported") { it.gearNotReported(); it.advance(3_000) },
        )
        val brakes = listOf(
            Setup("no brake") {},
            Setup("stale brake on") { it.brake(true); it.advance(3_000) },
            Setup("fresh brake on") { it.brake(true) },
            Setup("fresh brake off") { it.brake(false) },
        )
        var combinations = 0
        for (gear in gears) for (brake in brakes) for (speed in speeds) {
            // The stale samples are put first, then time moves on, then the fresh ones are added.
            val r = Rig().also { it.connect() }
            gear.apply(r)
            brake.apply(r)
            speed.apply(r)
            val decision = r.decision()
            assertFalse(
                "${gear.name}, ${brake.name}, ${speed.name} gave $decision",
                decision is DrivingDecision.VerifiedPark
            )
            assertTrue("${gear.name}, ${brake.name}, ${speed.name}", decision.restricted)
            combinations++
        }
        assertEquals(24, combinations)
    }

    // ------------------------------------------------------------------ ageing

    @Test
    fun parkEvidenceExpiresAfterItsFreshnessLimit() {
        rig.gear(GearPosition.PARK)
        rig.advance(2_000)
        assertEquals(park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
        rig.advance(1)
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), rig.decision())
    }

    @Test
    fun aStaleSpeedAboveZeroNoLongerCountsAgainstPark() {
        rig.speed(50.0)
        rig.advance(3_000)
        rig.gear(GearPosition.PARK)
        assertEquals("only fresh contrary evidence counts", park(ParkBasis.TRUSTED_GEAR_PARK), rig.decision())
    }

    @Test
    fun aSourceThatSaysItsGearIsInvalidIsNotEvidence() {
        rig.put(Signals.GEAR, SignalValue.Unknown(UnknownReason.INVALID))
        assertEquals(DrivingDecision.Unknown(UnknownCause.NO_FRESH_DATA), rig.decision())
    }

    @Test
    fun theDecisionIsRestrictedExactlyUnlessParkedOrOffTrip() {
        assertFalse(park(ParkBasis.TRUSTED_GEAR_PARK).restricted)
        assertFalse(DrivingDecision.OffTrip.restricted)
        assertTrue(DrivingDecision.Driving(DrivingReason.GEAR_NOT_PARK).restricted)
        UnknownCause.entries.forEach { assertTrue("$it", DrivingDecision.Unknown(it).restricted) }
    }

    @Test
    fun everyDecisionHasASummary() {
        listOf(
            park(ParkBasis.TRUSTED_GEAR_PARK), park(ParkBasis.TRUSTED_BRAKE_AND_ZERO_SPEED), DrivingDecision.OffTrip,
        ).plus(DrivingReason.entries.map { DrivingDecision.Driving(it) })
            .plus(UnknownCause.entries.map { DrivingDecision.Unknown(it) })
            .forEach { assertTrue(it.summary.isNotBlank()) }
        assertEquals(CAR, CAR)
    }
}
