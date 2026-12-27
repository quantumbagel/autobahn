// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleValidatorTest {
    private val registry = SignalRegistry.standard()
    private val rule = parkRule()

    private fun fields(r: AutomationRule) = RuleValidator.validate(r, registry).map { it.field }

    @Test
    fun badIdsAndNamesAreFound() {
        assertEquals(listOf("id"), fields(rule.copy(id = "Has Space")))
        assertEquals(listOf("name"), fields(rule.copy(name = " ")))
        assertEquals(listOf("name"), fields(rule.copy(name = "x".repeat(61))))
    }

    @Test
    fun triggersAreCheckedAgainstTheSignalRegistry() {
        assertEquals(listOf("trigger.dwellMs"), fields(rule.copy(trigger = Trigger.BecameParked(-1))))
        assertEquals(listOf("trigger.dwellMs"), fields(rule.copy(trigger = Trigger.BecameParked(30_001))))
        assertEquals(emptyList<String>(), fields(rule.copy(trigger = Trigger.BecameParked(0))))
        assertEquals(
            listOf("trigger.signal"),
            fields(rule.copy(trigger = Trigger.SignalCrossed("warp", Trigger.Direction.ABOVE, 1.0)))
        )
        assertEquals(
            listOf("trigger.signal"),
            fields(rule.copy(trigger = Trigger.SignalCrossed("gear", Trigger.Direction.ABOVE, 1.0)))
        )
        assertEquals(
            listOf("trigger.signal"),
            fields(rule.copy(trigger = Trigger.SignalCrossed("Not An Id", Trigger.Direction.ABOVE, 1.0)))
        )
        assertEquals(
            listOf("trigger.threshold"),
            fields(rule.copy(trigger = Trigger.SignalCrossed("speed", Trigger.Direction.ABOVE, Double.NaN)))
        )
    }

    @Test
    fun conditionsMustCompileAndBeYesOrNo() {
        assertEquals(
            emptyList<String>(),
            fields(rule.copy(conditions = listOf(Condition.Expr("speed < 5 km/h and not night"))))
        )
        val misspelt = RuleValidator.validate(rule.copy(conditions = listOf(Condition.Expr("fuel > 20 %"))), registry)
        assertEquals(listOf("conditions[0]"), misspelt.map { it.field })
        assertTrue(misspelt.single().message.contains("Unknown name 'fuel'"))
        val notBoolean = RuleValidator.validate(rule.copy(conditions = listOf(Condition.Expr("speed"))), registry)
        assertEquals("Make condition 1 a yes-or-no test. speed gives a speed.", notBoolean.single().message)
        assertEquals(listOf("conditions[0]"), fields(rule.copy(conditions = listOf(Condition.Expr("speed < 5 mi")))))
        assertEquals(listOf("conditions"), fields(rule.copy(conditions = List(5) { Condition.Expr("night") })))
    }

    @Test
    fun actionsAreOneToFiveWithSaneCommandsAndParameters() {
        assertEquals(listOf("actions"), fields(rule.copy(actions = emptyList())))
        assertEquals(listOf("actions"), fields(rule.copy(actions = List(6) { ActionSpec("go_home") })))
        assertEquals(listOf("actions[0]"), fields(rule.copy(actions = listOf(ActionSpec("Open App")))))
        assertEquals(
            listOf("actions[0].parameters"),
            fields(rule.copy(actions = listOf(ActionSpec("a", mapOf("k" to "v".repeat(201))))))
        )
    }

    @Test
    fun cooldownIsBounded() {
        assertEquals(emptyList<String>(), fields(rule.copy(limits = Limits(0))))
        assertEquals(listOf("limits.cooldownMs"), fields(rule.copy(limits = Limits(-1))))
        assertEquals(listOf("limits.cooldownMs"), fields(rule.copy(limits = Limits(86_400_001))))
    }
}
