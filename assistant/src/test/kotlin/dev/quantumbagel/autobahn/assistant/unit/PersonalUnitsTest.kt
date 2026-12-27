// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.vehicle.automation.Trigger
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The assistant says the car's values, and takes a threshold, in the person's units. The rule keeps the signal's. */
class PersonalUnitsTest {
    private fun TestScope.rig(provider: ScriptedProvider, confirmations: ScriptedConfirmations = ScriptedConfirmations()) =
        AssistantRig(
            { testScheduler.currentTime }, backgroundScope, corpus(), provider = provider, confirmations = confirmations,
            units = Units(UnitSystem.US, Locale.US),
        )

    @Test
    fun readingsAreGivenInThePersonsUnits() = runTest {
        val r = rig(ScriptedProvider(listOf(step(call("vehicle_reading", "signal" to "all")), say("ok"))))
        r.drive(100.0)
        r.reading(Signals.OUTSIDE_TEMP, SignalValue.Numeric(-10.0, SignalUnit.CELSIUS))
        r.reading(Signals.FUEL_LEVEL, SignalValue.Numeric(47.0, SignalUnit.PERCENT))
        val items = r.session.submit(UserInput.Typed("how fast?")).exec("vehicle_reading").result.items
        fun shown(id: String) = items.first { it.id == id }.fields.let { it["value"] to it["unit"] }
        assertEquals(JsonPrimitive(62.1) to JsonPrimitive("mph"), shown("speed"))
        assertEquals(JsonPrimitive(14.0) to JsonPrimitive("°F"), shown("outside_temp"))
        assertEquals(JsonPrimitive(47.0) to JsonPrimitive("%"), shown("fuel_level"))
        assertEquals(JsonPrimitive("unknown") to JsonPrimitive("mi"), shown("odometer"))
    }

    private fun propose(vararg more: Pair<String, Any>) = call(
        "automation_propose", "name" to "Fast", "trigger" to "signal_crossed", "action" to "open_app", "app" to "Moonfin",
        "direction" to "above", *more,
    )

    @Test
    fun aThresholdIsTakenInTheUnitItWasSaidInAndReadBackInIt() = runTest {
        val confirmations = ScriptedConfirmations(ConfirmationAnswer.APPROVED)
        val provider = ScriptedProvider(
            listOf(step(propose("signal" to "speed", "threshold" to 50, "threshold_unit" to "mph")), say("done")),
        )
        val r = rig(provider, confirmations)
        r.park()
        r.session.submit(UserInput.Typed("open Moonfin above 50 mph"))
        assertTrue(confirmations.asked.single().whatWillHappen.contains("When speed rises above 50 mph"))
        val trigger = r.engine.rules().single().trigger as Trigger.SignalCrossed
        assertEquals("stored as the signal is measured", 80.4672, trigger.threshold, 1e-9)
    }

    @Test
    fun aUnitThatDoesNotMeasureTheSignalMakesNoRule() = runTest {
        val r = rig(
            ScriptedProvider(listOf(step(propose("signal" to "speed", "threshold" to 50, "threshold_unit" to "mi")), say("no"))),
            ScriptedConfirmations(ConfirmationAnswer.APPROVED),
        )
        r.park()
        val result = r.session.submit(UserInput.Typed("open Moonfin above 50 miles")).exec("automation_propose").result
        assertEquals(ResultStatus.REJECTED, result.status)
        assertTrue(r.engine.rules().isEmpty())
    }
}
