// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.examples.TripCostTool
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.PlainResults
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A brand-new tool is registered and used in a conversation without editing the session or the prompt builder. */
class ExtensibilityTest {
    @Test
    fun aNewToolReachesTheDeclarationsAndAConversation() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("trip_cost", "price_per_litre" to 1.8, "litres_per_100km" to 6.0)),
                say("About that much.")
            )
        )
        lateinit var r: dev.quantumbagel.autobahn.assistant.fake.AssistantRig
        r = rig(provider = provider, extraTools = listOf(TripCostTool { r.monitor }))
        r.park()
        r.reading(Signals.TRIP_DISTANCE, SignalValue.Numeric(150.0, SignalUnit.KM))

        val out = r.session.submit(UserInput.Typed("what has this trip cost in fuel so far?"))

        assertEquals(TurnStatus.COMPLETED, out.status)
        // Its own group, one line in the class, and "cost" is a word of it.
        val request = provider.requests.first()
        val declaration = request.tools.single { it.name == "trip_cost" }
        assertTrue(declaration.description.startsWith("Estimate the fuel cost"))
        assertEquals(
            setOf("distance_km", "price_per_litre", "litres_per_100km"),
            (declaration.parameters["properties"] as JsonObject).keys
        )
        val result = out.exec("trip_cost").result
        assertEquals(ResultStatus.OK, result.status)
        assertEquals(JsonPrimitive(true), result.facts["distance_from_trip"])
        assertEquals("told without its details, it still says what it was", listOf("Done: trip cost."), PlainResults.of(out.executions))
    }

    @Test
    fun aNewToolThatIsOffIsNotDeclaredAndTheModelIsToldWhy() = runTest {
        val provider = ScriptedProvider(listOf(say("Prices are off."), say("Hello.")))
        var why: String? = "No price service is set up. One can be added in Settings, Prices."
        val tool = object : Tool by TripCostTool({ error("not run") }) {
            override val group = ToolGroup.CORE
            override fun availability() = why?.let(Availability::Unavailable) ?: Availability.Available
        }
        val r = rig(provider = provider, extraTools = listOf(tool))
        r.session.submit(UserInput.Typed("what has this trip cost?"))
        why = null
        r.session.submit(UserInput.Typed("and now?"))
        val (off, on) = provider.requests
        assertTrue(off.tools.none { it.name == "trip_cost" })
        assertTrue(off.system, off.system.endsWith("\n- trip cost: No price service is set up. One can be added in Settings, Prices."))
        assertTrue(on.tools.any { it.name == "trip_cost" })
        assertFalse(on.system, "price service" in on.system)
    }

    @Test(expected = IllegalArgumentException::class)
    fun twoToolsCannotShareAName() {
        val monitor = rigMonitor()
        ToolRegistry.EMPTY.with(TripCostTool { monitor }).with(TripCostTool { monitor })
    }

    private fun rigMonitor(): dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor {
        val clock = dev.quantumbagel.autobahn.vehicle.time.ManualClock(0)
        val store = dev.quantumbagel.autobahn.vehicle.signals.SignalStore(
            dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry.standard(),
            clock
        )
        return dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor(store, clock)
    }
}
