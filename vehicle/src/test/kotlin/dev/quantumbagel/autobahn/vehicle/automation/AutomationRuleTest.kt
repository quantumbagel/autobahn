// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRuleTest {
    private val rule = parkRule()

    @Test
    fun aNewRuleIsNotApprovedAndNotActive() {
        assertFalse(rule.isApproved)
        assertFalse(rule.isActive)
        assertNull(rule.approval)
    }

    @Test
    fun approvalIsBoundToTheDefinitionItWasGivenFor() {
        val approved = rule.approvedAs("user", 100)
        assertTrue(approved.isApproved)
        assertTrue(approved.isActive)
        assertEquals("user", approved.approval!!.approvedBy)
        assertEquals(100L, approved.approval.approvedAtMs)

        val changed = approved.copy(conditions = listOf(Condition.Expr("night")))
        assertFalse("changing the conditions invalidates the approval", changed.isApproved)
    }

    @Test
    fun everyPartOfTheDefinitionChangesTheFingerprintButNameAndPauseDoNot() {
        val base = rule.fingerprint
        assertNotEquals(base, rule.copy(trigger = Trigger.BecameParked(2_000)).fingerprint)
        assertNotEquals(base, rule.copy(trigger = Trigger.StartedDriving()).fingerprint)
        assertNotEquals(base, rule.copy(conditions = listOf(Condition.Expr("night"))).fingerprint)
        assertNotEquals(base, rule.copy(actions = rule.actions + ActionSpec("go_home")).fingerprint)
        assertNotEquals(
            base,
            rule.copy(actions = listOf(rule.actions[0].copy(parameters = mapOf("app" to "other")))).fingerprint
        )
        assertNotEquals(
            base,
            rule.copy(actions = listOf(rule.actions[0].copy(allowance = Allowance.ANY_STATE))).fingerprint
        )
        assertNotEquals(base, rule.copy(limits = Limits(1_000, true)).fingerprint)
        assertEquals(base, rule.copy(name = "Another name", paused = true, revision = 9).fingerprint)
    }

    @Test
    fun parameterOrderDoesNotChangeTheFingerprint() {
        val a = rule.copy(actions = listOf(ActionSpec("open_app", linkedMapOf("a" to "1", "b" to "2"))))
        val b = rule.copy(actions = listOf(ActionSpec("open_app", linkedMapOf("b" to "2", "a" to "1"))))
        assertEquals(a.fingerprint, b.fingerprint)
    }

    @Test
    fun rulesRoundTripThroughVersionedJsonWithTheirApproval() {
        val rules = listOf(
            parkRule("a").approvedAs("user", 5),
            AutomationRule(
                id = "b", name = "Fuel", trigger = Trigger.SignalCrossed("fuel_level", Trigger.Direction.BELOW, 15.0),
                conditions = listOf(Condition.Expr("not night")),
                actions = listOf(ActionSpec("show_notice", mapOf("text" to "Low fuel"), Allowance.ANY_STATE)),
                limits = Limits(0, true), paused = true,
            ),
            AutomationRule("c", "Drive", Trigger.StartedDriving(250), emptyList(), listOf(ActionSpec("go_home"))),
        )
        val text = RuleBookJson.encode(rules)
        assertTrue(text.contains("\"schemaVersion\": 1"))
        assertTrue(text.contains("\"type\": \"became_parked\""))
        val decoded = (RuleBookJson.decode(text) as Decoded.Ok).value
        assertEquals(rules, decoded)
        assertTrue("an approval survives a restart", decoded[0].isActive)
        assertFalse(decoded[1].isApproved)
    }

    @Test
    fun aDocumentOfAnotherSchemaVersionIsNotReadAndNothingIsGuessed() {
        val text = RuleBookJson.encode(listOf(rule)).replace("\"schemaVersion\": 1", "\"schemaVersion\": 2")
        assertEquals(Decoded.UnsupportedVersion(2, 1), RuleBookJson.decode(text))
        assertEquals(Decoded.UnsupportedVersion(null, 1), RuleBookJson.decode("{\"rules\":[]}"))
    }

    @Test
    fun malformedOrUnknownContentIsReportedNotThrown() {
        assertTrue(RuleBookJson.decode("not json") is Decoded.Malformed)
        assertTrue(RuleBookJson.decode("{\"schemaVersion\":1,\"rules\":[{\"id\":\"x\"}]}") is Decoded.Malformed)
        val unknownKey = RuleBookJson.encode(listOf(rule))
            .replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"surprise\": true,")
        assertTrue("unknown keys are not silently ignored", RuleBookJson.decode(unknownKey) is Decoded.Malformed)
        val unknownTrigger = RuleBookJson.encode(listOf(rule)).replace("became_parked", "teleports")
        assertTrue(RuleBookJson.decode(unknownTrigger) is Decoded.Malformed)
    }

    @Test
    fun conservativeDefaultsApply() {
        assertEquals(Allowance.VERIFIED_PARK_ONLY, ActionSpec("anything").allowance)
        assertEquals(60_000L, Limits().cooldownMs)
        assertFalse(Limits().oncePerTrip)
        assertEquals(1_000L, Trigger.DEFAULT_DWELL_MS)
        assertEquals(1_000L, Trigger.BecameParked().dwellMs)
    }

    @Test
    fun aValidRuleHasNoProblems() {
        assertEquals(emptyList<RuleProblem>(), RuleValidator.validate(rule, SignalRegistry.standard()))
    }
}
