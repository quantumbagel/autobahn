// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.fixture
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.policy.DecisionCode
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import dev.quantumbagel.autobahn.vehicle.policy.DrivingReason
import dev.quantumbagel.autobahn.vehicle.policy.UnknownCause
import dev.quantumbagel.autobahn.vehicle.replay.ReplaySession
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasonCodesTest {
    private val everyReason: List<Reason> = listOf(
        Reason.Unapproved, Reason.Paused, Reason.NoCarSession, Reason.Armed, Reason.DwellPending(1),
        Reason.SignalUnknown(UnknownCause.NO_FRESH_DATA, "x"),
        Reason.PolicyRestricted(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)),
        Reason.ConditionFalse("c", "d"), Reason.ConditionUnknown("c", "w"), Reason.CooldownActive(5),
        Reason.AlreadyRanThisTrip(RunKey("r", "s", 1)),
    ) + NotArmedCause.entries.map { Reason.NotArmed(it) }

    @Test
    fun theWireNamesAreStable() {
        assertEquals(
            listOf(
                "unapproved", "paused", "no_car_session", "not_armed_no_session", "not_armed_driving_not_observed",
                "not_armed_park_not_observed", "not_armed_other_side_not_observed", "already_fired", "armed",
                "dwell_pending", "signal_unknown", "policy_restricted", "condition_false", "condition_unknown",
                "cooldown_active", "already_ran_this_trip",
            ),
            ReasonCode.entries.map { it.wire },
        )
    }

    @Test
    fun codesAreUniqueAndWireNamesAreLowerSnakeCase() {
        assertEquals(ReasonCode.entries.size, ReasonCode.entries.map { it.wire }.distinct().size)
        assertEquals(ReasonCode.entries.size, ReasonCode.entries.map { it.name }.distinct().size)
        ReasonCode.entries.forEach { assertTrue(it.wire, Regex("[a-z]+(_[a-z]+)*").matches(it.wire)) }
        // Distinct kinds of reason never share a code (the three NotArmed causes with their own sentence differ too).
        val byKind = everyReason.groupBy { it::class }.values.map { it.map { r -> r.code }.distinct() }
        assertEquals(everyReason.map { it.code }.distinct().size, everyReason.map { it.code }.toSet().size)
        assertTrue(byKind.all { it.isNotEmpty() })
    }

    @Test
    fun everyReasonHasACodeAndEveryCodeIsUsed() {
        assertEquals(ReasonCode.entries.toSet(), everyReason.map { it.code }.toSet())
        // The code is separate from the sentence: sentences are prose, never snake_case wire names.
        everyReason.forEach { assertTrue(it.text, !it.text.contains('_')) }
    }

    @Test
    fun policyReasonsCarryThePoliciesOwnCode() {
        assertEquals(
            DecisionCode.UNKNOWN_NO_FRESH_DATA,
            Reason.SignalUnknown(UnknownCause.NO_FRESH_DATA, "x").decisionCode,
        )
        assertEquals(
            DecisionCode.DRIVING_SPEED,
            Reason.PolicyRestricted(DrivingDecision.Driving(DrivingReason.SPEED_ABOVE_ZERO)).decisionCode,
        )
        assertNull(Reason.Armed.decisionCode)
    }

    @Test
    fun theAcceptanceReplayIsExplainedInCodesAtEveryPhase() = runTest {
        val s = ReplaySession(fixture("acceptance-drive-light-gap-park")).also { it.install(parkRule()) }
        val codes = { s.explain("on-park").reasonCodes }

        s.runTo("driving")
        assertEquals(listOf(ReasonCode.ARMED, ReasonCode.POLICY_RESTRICTED), codes())
        assertEquals(DecisionCode.DRIVING_SPEED, s.explain("on-park").reasons.last().decisionCode)

        s.runTo("gap")
        assertEquals(listOf(ReasonCode.ARMED, ReasonCode.SIGNAL_UNKNOWN, ReasonCode.POLICY_RESTRICTED), codes())
        assertEquals(DecisionCode.UNKNOWN_NO_FRESH_DATA, s.explain("on-park").reasons[1].decisionCode)

        s.runTo("dwell")
        assertEquals(listOf(ReasonCode.DWELL_PENDING), codes())

        s.runTo("fired")
        assertEquals(listOf(ReasonCode.ALREADY_FIRED, ReasonCode.COOLDOWN_ACTIVE), codes())
    }

    @Test
    fun anUnapprovedRuleIsOneCode() {
        val s = ReplaySession(fixture("connect-while-parked"))
        s.engine.propose(parkRule())
        assertEquals(listOf(ReasonCode.UNAPPROVED), s.explain("on-park").reasonCodes)
    }
}
