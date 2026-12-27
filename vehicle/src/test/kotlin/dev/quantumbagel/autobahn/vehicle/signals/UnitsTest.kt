// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.signals

import dev.quantumbagel.autobahn.vehicle.automation.ActionSpec
import dev.quantumbagel.autobahn.vehicle.automation.Allowance
import dev.quantumbagel.autobahn.vehicle.automation.AutomationRule
import dev.quantumbagel.autobahn.vehicle.automation.Condition
import dev.quantumbagel.autobahn.vehicle.automation.Limits
import dev.quantumbagel.autobahn.vehicle.automation.RulePreviewer
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class UnitsTest {
    private val metric = Units(UnitSystem.METRIC, Locale.US)
    private val us = Units(UnitSystem.US, Locale.US)
    private val uk = Units(UnitSystem.UK, Locale.UK)

    private fun Units.shown(amount: Double, unit: SignalUnit) = "${number(amount, unit)} ${symbol(unit)}"

    @Test
    fun everySystemReadsTheSameCarInItsOwnUnits() {
        val speed = SignalUnit.KM_PER_H
        assertEquals(listOf("100 km/h", "62 mph", "62 mph"), listOf(metric, us, uk).map { it.shown(100.0, speed) })
        assertEquals(listOf("42.3 km", "26.3 mi", "26.3 mi"), listOf(metric, us, uk).map { it.shown(42.25, SignalUnit.KM) })
        val cold = listOf(metric, us, uk).map { it.shown(-4.5, SignalUnit.CELSIUS) }
        assertEquals(listOf("-4.5 °C", "24 °F", "-4.5 °C"), cold)
        assertEquals("47 %", us.shown(47.0, SignalUnit.PERCENT))
    }

    @Test
    fun numbersAreWrittenAsTheLocaleWritesThem() {
        val german = Units(UnitSystem.METRIC, Locale.GERMANY)
        assertEquals("4,5", german.number(4.5, SignalUnit.CELSIUS))
        assertEquals("123.457", german.number(123_456.7, SignalUnit.KM))
        assertEquals("76,712", us.number(123_456.7, SignalUnit.KM))
        assertEquals("0", us.number(0.0, SignalUnit.KM_PER_H))
        assertEquals("never minus nothing", "0", metric.number(-0.01, SignalUnit.CELSIUS))
        assertEquals("2.4", us.number(2.4, null))
    }

    @Test
    fun theRegionChoosesTheSystem() {
        val expected = mapOf(
            "US" to UnitSystem.US, "us" to UnitSystem.US, "LR" to UnitSystem.US, "GB" to UnitSystem.UK,
            "IM" to UnitSystem.UK, "DE" to UnitSystem.METRIC, "CA" to UnitSystem.METRIC, "IE" to UnitSystem.METRIC,
            "" to UnitSystem.METRIC,
        )
        for ((region, system) in expected) assertEquals(region, system, UnitSystem.of(region))
    }

    @Test
    fun aRuleIsReadInThePersonsUnitsAndStaysTheSameRule() {
        val rule = AutomationRule(
            id = "r", name = "Under 5 km left",
            trigger = Trigger.SignalCrossed("speed", Trigger.Direction.ABOVE, 80.4672),
            conditions = listOf(Condition.Expr("outside_temp > -3 °C and fuel_range <16.09344km and fuel_level > 20 %")),
            actions = listOf(ActionSpec("open_app", mapOf("label" to "Couch to 5 km"), Allowance.ANY_STATE)),
            limits = Limits(60_000, false),
        )
        val own = RulePreviewer.preview(rule, SignalRegistry.standard())
        val shown = us.say(own)
        assertEquals("When speed rises above 50 mph", shown.trigger)
        assertEquals("Only if the outside temperature is above 26.6 °F and the fuel range is below 10 mi and the fuel level is above 20 %", shown.conditions.single())
        assertEquals(own.name, shown.name)
        assertEquals(own.actions, shown.actions)
        assertEquals(own.fingerprint, shown.fingerprint)
        assertEquals("written in miles, read in kilometres", "speed < 80.5 km/h", metric.say("speed < 50 mph"))
        assertEquals(own, metric.say(own))
    }

    @Test
    fun theEnginesSentencesAreConvertedAndNamesAreNot() {
        assertEquals("speed is 24.9 mph (simulated)", uk.say("speed is 40.0 km/h (simulated)"))
        assertEquals("It ran when speed rose above 31.1 mph.", us.say("It ran when speed rose above 50 km/h."))
        val name = "Opened Couch to 5 km in a new window."
        assertEquals(name, us.say(name))
    }

    @Test
    fun aTimeOfDayIsReadOnThePersonsClock() {
        val twelve = us.copy(hour24 = false)
        assertEquals("At 08:05 on weekdays", us.say("At 08:05 on weekdays"))
        assertEquals("At ${twelve.time(485)} on weekdays", twelve.say("At 08:05 on weekdays"))
        assertTrue(twelve.time(485), twelve.time(485).matches(Regex("8:05\\hAM")))
        assertEquals("Ran at ${twelve.time(0)}.", twelve.say("Ran at 00:00."))
        assertEquals("a score is not a time", "It ended 12:30 up", twelve.say("It ended 12:30 up"))
    }
}
