// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.examples.tirepressure

import androidx.compose.runtime.getValue
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.extensions.AutobahnExtension
import dev.quantumbagel.autobahn.extensions.ExtensionContext
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * An example extension, complete in this one file: a vehicle signal (the lowest tire pressure the car reports) and an
 * assistant tool that reads it, with its source and age or an explicit unknown. An extension is wired only by being
 * listed in `Extensions.ALL`. This one is not, and lives with the tests: no head unit feeds its signal today, so in the
 * app it could only ever say "unknown". `:vehicle`'s units have no pressure unit, so the value is kPa by this example's
 * own definition and the unit is written here.
 */
object TirePressureExample : AutobahnExtension {
    val SIGNAL: SignalId = SignalId("tire_pressure_min")
    const val TOOL_NAME: String = "tire_pressure"
    const val UNIT: String = "kPa"

    override val signals: List<SignalDescriptor> = listOf(
        SignalDescriptor(SIGNAL, "Lowest tire pressure", ValueKind.NUMBER, unit = null, freshnessMs = 60_000),
    )

    override fun tools(context: ExtensionContext): List<Tool> = listOf(TirePressureTool { context.monitor().view() })
}

/** The reading as the tool says it: kPa text, or unknown with `:vehicle`'s reason; source and age. */
data class TirePressureReading(
    val kpa: String?,
    val unknownReason: String?,
    val provider: String?,
    val ageMs: Long?,
) {
    companion object {
        fun from(view: VehicleView, locale: Locale = Locale.getDefault()): TirePressureReading {
            val r = view.signals.reading(TirePressureExample.SIGNAL)
            val v = r.value
            return if (v is SignalValue.Numeric && r.freshness == Freshness.FRESH) {
                TirePressureReading(Units.format(v.amount, 1, locale), null, r.source?.provider, r.ageMs)
            } else {
                val reason = (v as? SignalValue.Unknown)?.reason?.name?.lowercase() ?: "stale"
                TirePressureReading(null, reason, r.source?.provider, r.ageMs)
            }
        }
    }
}

/** The assistant's way to the same reading, gated and declared like every other tool. */
class TirePressureTool(private val view: () -> VehicleView) : Tool {
    override val name: String = TirePressureExample.TOOL_NAME
    override val description: String =
        "The lowest tire pressure the car reports, in kPa, with its source and age. Says unknown, and why, when the car has not reported it recently; never guess a value."
    override val params: List<Param> = emptyList()
    override val capability: ToolCapability = ToolCapability.VEHICLE_DATA
    override val sensitivity: Sensitivity = Sensitivity.READ
    override val ownFields: Set<String> = setOf("value", "unit", "source", "age_ms", "unknown_reason")
    override val ownMessages: Boolean = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val r = TirePressureReading.from(view(), Locale.ROOT)
        val item = ResultItem(
            id = TirePressureExample.SIGNAL.value, kind = "reading",
            fields = mapOf(
                "value" to (r.kpa?.let { JsonPrimitive(it) } ?: JsonPrimitive("unknown")),
                "unit" to JsonPrimitive(TirePressureExample.UNIT),
                "source" to (r.provider?.let { JsonPrimitive(it) } ?: JsonNull),
                "age_ms" to (r.ageMs?.let { JsonPrimitive(it) } ?: JsonNull),
                "unknown_reason" to (r.unknownReason?.let { JsonPrimitive(it) } ?: JsonNull),
            ),
        )
        val message = if (r.kpa != null) "Lowest tire pressure ${r.kpa} ${TirePressureExample.UNIT}." else
            "Tire pressure is unknown (${r.unknownReason})."
        return ctx.result(this, ResultStatus.OK, message, items = listOf(item))
    }
}
