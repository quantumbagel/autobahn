// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.extensions

import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.examples.tirepressure.TirePressureExample
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalDescriptor
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.coroutines.flow.StateFlow

/** What an extension's renderers and tools may read: the device's driving monitor and its vehicle frames. */
class ExtensionContext(val monitor: () -> DrivingMonitor, val vehicle: () -> StateFlow<VehicleFrame>)

/**
 * A self-contained feature: tiles (`:core`'s registry, with the app renderer for each), vehicle signals (`:vehicle`'s
 * registry) and assistant tools (`AssistantDeps.extraTools`). Everything goes through the registries the built-ins
 * use, so the shell, the solver, the edit pipeline and the assistant's prompt need no change: fit validation, the
 * driving check, hit-testing and the tool gate all read the registries.
 */
interface AutobahnExtension {
    val tiles: List<TileDefinition> get() = emptyList()

    /** The renderer for each of [tiles], by tile id. */
    fun renderers(context: ExtensionContext): Map<String, TileRenderer> = emptyMap()

    val signals: List<SignalDescriptor> get() = emptyList()

    fun tools(context: ExtensionContext): List<Tool> = emptyList()
}

/** The one place extensions are listed. Adding one is one line here; the app container folds them in. */
object Extensions {
    val ALL: List<AutobahnExtension> = listOf(TirePressureExample)

    fun signals(base: SignalRegistry, all: List<AutobahnExtension> = ALL): SignalRegistry =
        all.flatMap { it.signals }.fold(base) { r, d -> r.with(d) }

    fun tiles(base: TileRegistry, all: List<AutobahnExtension> = ALL): TileRegistry =
        all.flatMap { it.tiles }.fold(base) { r, d -> r.with(d) }

    fun renderers(base: TileRenderers, context: ExtensionContext, all: List<AutobahnExtension> = ALL): TileRenderers =
        all.flatMap { e ->
            val byId = e.renderers(context)
            // Every tile an extension registers must come with its renderer, so none can appear as "unknown".
            e.tiles.forEach { require(it.id in byId) { "extension tile ${it.id} has no renderer" } }
            byId.entries
        }.fold(base) { r, (id, renderer) -> r.with(id, renderer) }

    fun tools(context: ExtensionContext, all: List<AutobahnExtension> = ALL): List<Tool> =
        all.flatMap { it.tools(context) }
}
