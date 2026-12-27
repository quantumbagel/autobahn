// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import dev.quantumbagel.autobahn.vehicle.expr.ExprNames
import dev.quantumbagel.autobahn.vehicle.expr.ExprUnit
import dev.quantumbagel.autobahn.vehicle.parkRule
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleDraftTest {
    private val registry = SignalRegistry.standard()
    private val names = ExprNames.of(registry)
    private val words = RuleWords(registry)

    @Test
    fun everyKindOfConditionReadsAsAPersonWouldSayIt() {
        val said = mapOf(
            "fuel_level < 20 %" to "the fuel level is below 20 %",
            "20 % > fuel_level" to "the fuel level is below 20 %",
            "outside_temp >= -3 °C" to "the outside temperature is -3 °C or more",
            "gear == reverse" to "the gear is Reverse",
            "night" to "it's dark",
            "not night" to "it's light",
            "parking_brake == true" to "the parking brake is on",
            "parking_brake != true" to "the parking brake is off",
            "is_parked and fuel_low" to "you're parked and fuel is low",
            "not is_parked or speed > 5 km/h" to "you aren't parked or the speed is above 5 km/h",
        )
        for ((text, expected) in said) assertEquals(text, expected, words.condition(text))
    }

    @Test
    fun aFormulaStaysAFormulaWithTheReadingsByName() {
        assertEquals("min(fuel level, battery level) < 20 %", words.condition("min(fuel_level, battery_level) < 20 %"))
        // Which goes with which only the formula can say.
        assertEquals("night and speed > 5 km/h or parked", words.condition("night and speed > 5 km/h or is_parked"))
        assertEquals("an unreadable one is not made up", "fuel level <", words.condition("fuel_level <"))
        assertEquals("only readings are renamed", "open_app fuel level", words.plain("open_app fuel_level"))
    }

    @Test
    fun aConditionIsReadIntoItsSimplestForm() {
        val level = DraftCondition.read("20 % > fuel_level", names) as DraftCondition.Level
        assertEquals("fuel_level", level.signal)
        assertTrue(!level.above)
        assertEquals(20.0, level.amount, 0.0)
        assertEquals(ExprUnit.PERCENT, level.unit)
        assertEquals("opening it changes nothing", "20 % > fuel_level", level.text)
        assertEquals("fuel_level < 25 %", DraftCondition.Level("fuel_level", false, 25.0, ExprUnit.PERCENT).text)

        assertEquals(false, (DraftCondition.read("not night", names) as DraftCondition.Switched).on)
        assertEquals("not is_parked", DraftCondition.Switched(RuleWords.PARKED, false).text)
        for (text in listOf("speed <= 5 km/h", "is_parked and night", "min(speed, 5 km/h) > 3 km/h", "nonsense(")) {
            assertEquals(text, DraftCondition.Formula(text), DraftCondition.read(text, names))
        }
    }

    @Test
    fun openingARuleAndSavingItUnchangedKeepsItsFingerprint() {
        val rule = parkRule(conditions = listOf(Condition.Expr("fuel_level<20%"), Condition.Expr("not   night")))
        val draft = RuleDraft.of(rule, registry)
        assertEquals(rule.fingerprint, draft.rule(rule.id)!!.fingerprint)
        assertEquals(rule.id, draft.ruleId)
    }

    @Test
    fun aRuleNeedsATriggerAndSomethingToDo() {
        assertNull(RuleDraft(trigger = Trigger.BecameParked()).rule("r"))
        assertNull(RuleDraft(actions = listOf(ActionSpec("open_app"))).rule("r"))
        val rule = RuleDraft(name = "  ", trigger = Trigger.BecameParked(), actions = listOf(ActionSpec("open_app")))
            .rule("r", name = "Open Music when you park")!!
        assertEquals("Open Music when you park", rule.name)
        assertTrue(RuleValidator.validate(rule, registry).isEmpty())
    }

    @Test
    fun anEmptiedLevelIsMissingNotTheLastNumber() {
        val open = listOf(ActionSpec("open_app"))
        val trigger = Trigger.SignalCrossed("speed", Trigger.Direction.ABOVE, Double.NaN)
        assertEquals(RuleDraft.Missing.LEVEL, RuleDraft(trigger = trigger, actions = open).missing)
        assertNull(RuleDraft(trigger = trigger, actions = open).rule("r", "R"))
        val condition = DraftCondition.Level("speed", true, Double.NaN, ExprUnit.KMH)
        val draft = RuleDraft(trigger = Trigger.BecameParked(), conditions = listOf(condition), actions = open)
        assertEquals(RuleDraft.Missing.LEVEL, draft.missing)
        assertNull(draft.copy(conditions = listOf(condition.copy(amount = 5.0))).missing)
    }

    @Test
    fun idsComeFromTheNameAndNeverClash() {
        assertEquals("music-when-i-park", RuleDraft.newId("Music, when I park!", emptySet()))
        assertEquals("rule-2", RuleDraft.newId("音楽", setOf("rule")))
        val long = RuleDraft.newId("a".repeat(31) + " b", setOf("a".repeat(31)))
        assertEquals("a".repeat(31) + "-2", long)
    }
}
