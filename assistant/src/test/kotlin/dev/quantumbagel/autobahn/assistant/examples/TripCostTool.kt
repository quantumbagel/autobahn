// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.examples

import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * An example of adding a tool: one class, registered with `ToolRegistry.with(TripCostTool { monitor })` where the app
 * builds its registry. The session, the prompt builder, the gate and the disclosure filter are not edited; they read
 * the tool's name, group, description, parameters, capability, sensitivity and declared fields.
 *
 * It estimates fuel cost for a distance from a price the person gives and, when known, the car's trip distance.
 */
class TripCostTool(private val monitor: () -> DrivingMonitor) : Tool {
    override val name = "trip_cost"
    override val group = ToolGroup("trip", "what a drive costs")
    override val sayings = Sayings(Topic("trip", "Trip costs", "work out what a trip costs"), "What did this trip cost?")
    override val description =
        "Estimate the fuel cost of a distance from a price per litre and a consumption in litres per 100 km."
    override val params = listOf(
        Param(
            "distance_km",
            ParamType.NUMBER,
            "The distance; omit to use this trip's distance so far.",
            required = false
        ),
        Param("price_per_litre", ParamType.NUMBER, "Fuel price per litre."),
        Param("litres_per_100km", ParamType.NUMBER, "Consumption (default 7)."),
    )
    override val capability = ToolCapability("trip_cost")
    override val sensitivity = Sensitivity.READ

    // Only these reach the provider. Text from outside would be named in `outsideFields`.
    override val ownFields = setOf("cost", "distance_km", "distance_from_trip")
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val tripKm = (monitor().view().signals.reading(Signals.TRIP_DISTANCE).value as? SignalValue.Numeric)?.amount
        val km = args.double("distance_km") ?: tripKm
        ?: return ctx.result(this, ResultStatus.REJECTED, "No distance given and the trip distance is unknown.")
        val cost = km * (args.double("litres_per_100km") ?: 7.0) / 100.0 * args.double("price_per_litre")!!
        return ctx.result(
            this, ResultStatus.OK, String.format(Locale.ROOT, "About %.2f for %.1f km.", cost, km),
            facts = mapOf(
                "cost" to JsonPrimitive(cost),
                "distance_km" to JsonPrimitive(km),
                "distance_from_trip" to JsonPrimitive(args.double("distance_km") == null)
            ),
        )
    }
}
