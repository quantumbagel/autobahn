// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.policy

import org.junit.Assert.assertEquals
import org.junit.Test

class CapabilityPolicyTest {
    /** Decided 2026-12-23: driving state restricts nothing a person asks for. */
    @Test
    fun everyCapabilityIsPermittedInEveryDrivingState() {
        val every = listOf(DrivingDecision.VerifiedPark(ParkBasis.TRUSTED_GEAR_PARK), DrivingDecision.OffTrip) +
                DrivingReason.entries.map { DrivingDecision.Driving(it) } +
                UnknownCause.entries.map { DrivingDecision.Unknown(it) }
        every.forEach { decision ->
            assertEquals("$decision", Capability.entries.toSet(), CapabilityPolicy.permitted(decision))
        }
    }
}
