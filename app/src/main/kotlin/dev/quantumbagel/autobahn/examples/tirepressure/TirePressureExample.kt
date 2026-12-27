// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.examples.tirepressure

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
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
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.tile.SimpleTile
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.drive.VehicleTileModel
import dev.quantumbagel.autobahn.extensions.AutobahnExtension
import dev.quantumbagel.autobahn.extensions.ExtensionContext
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.vehicle.policy.VehicleView
import dev.quantumbagel.autobahn.vehicle.signals.Freshness
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.ValueKind
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * An example extension, complete in this one package: a vehicle signal (the lowest tire pressure the car reports), a
 * tile that shows it with its source and age or an explicit unknown, and an assistant tool that reads it. It is wired
 * only by being listed in `Extensions.ALL`; no shell, solver, edit-pipeline or prompt code names it.
 *
 * No head unit feeds this signal today, so with a real car the tile says "Unknown" and why; tests and a future source
 * feed it as `:vehicle` samples. `:vehicle`'s units have no pressure unit, so the value is kPa by this example's
 * own definition and the unit is written here.
 */
object TirePressureExample : AutobahnExtension {
    const val TILE_ID: String = "tire_pressure"
    val SIGNAL: SignalId = SignalId("tire_pressure_min")
    const val TOOL_NAME: String = "tire_pressure"
    const val UNIT: String = "kPa"

    override val signals: List<SignalDescriptor> = listOf(
        SignalDescriptor(SIGNAL, "Lowest tire pressure", ValueKind.NUMBER, unit = null, freshnessMs = 60_000),
    )

    override val tiles: List<TileDefinition> = listOf(SimpleTile(TILE_ID, "Tire pressure", DpSize(160.0, 120.0)))

    override fun renderers(context: ExtensionContext): Map<String, TileRenderer> =
        mapOf(TILE_ID to TirePressureTileRenderer(context.vehicle()))

    override fun tools(context: ExtensionContext): List<Tool> = listOf(TirePressureTool { context.monitor().view() })
}

/** The reading as the tile and the tool say it: kPa text, or unknown with `:vehicle`'s reason; source and age. */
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
                TirePressureReading(VehicleTileModel.formatAmount(v.amount, locale), null, r.source?.provider, r.ageMs)
            } else {
                val reason = (v as? SignalValue.Unknown)?.reason?.name?.lowercase() ?: "stale"
                TirePressureReading(null, reason, r.source?.provider, r.ageMs)
            }
        }
    }
}

class TirePressureTileRenderer(private val frames: StateFlow<VehicleFrame>) : TileRenderer {
    override val title: Int get() = R.string.example_tire_title

    @Composable
    override fun Content(context: TileContext) {
        val frame by frames.collectAsStateWithLifecycle()
        val locale = LocalLocale.current.platformLocale
        val r = remember(frame, locale) { TirePressureReading.from(frame.view, locale) }
        val palette = LocalPalette.current
        val muted = palette.onSurfaceMuted.toColor()
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text(
                stringResource(R.string.example_tire_title),
                style = MaterialTheme.typography.labelLarge,
                color = muted
            )
            Spacer(Modifier.weight(1f))
            Text(
                r.kpa?.let { stringResource(R.string.example_tire_value, it, TirePressureExample.UNIT) }
                    ?: stringResource(R.string.value_unknown),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Medium,
                color = (if (r.kpa == null) palette.onSurfaceMuted else palette.onSurface).toColor(),
                maxLines = 1,
            )
            Text(
                if (r.kpa == null) stringResource(R.string.example_tire_unknown)
                else stringResource(
                    R.string.example_tire_source, r.provider ?: "?",
                    String.format(locale, "%.1f", (r.ageMs ?: 0L) / 1000.0),
                ),
                style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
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
