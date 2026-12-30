// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.tile

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLimits

/** What a press on a tile did. */
sealed interface TapEffect {
    data object None : TapEffect

    data class Changed(val description: String) : TapEffect
}

/**
 * A window with content of Autobahn's own. Nobody can open one: a safe start shows the only one there is, and tests bring
 * theirs to have something to press. This is what the solver, fit validation and the headless dashboard need to know.
 *
 * @property minSize the least room the tile is legible in, at text scale 1 (fit validation scales it).
 */
interface TileDefinition {
    val id: String
    val title: String
    val minSize: DpSize

    fun onTap(pane: PaneId): TapEffect = TapEffect.None
}

/** A tile with no tap behaviour of its own. */
data class SimpleTile(
    override val id: String,
    override val title: String,
    override val minSize: DpSize,
) : TileDefinition

/** An immutable set of tiles by id. [with] returns a new registry; ids are unique. */
class TileRegistry private constructor(private val byId: Map<String, TileDefinition>) {
    operator fun get(id: String): TileDefinition? = byId[id]

    val all: List<TileDefinition> get() = byId.values.toList()

    fun with(definition: TileDefinition): TileRegistry {
        require(ScreenLimits.TILE_ID.matches(definition.id)) { "tile id must match ${ScreenLimits.TILE_ID.pattern}: ${definition.id}" }
        require(definition.id !in byId) { "a tile with id ${definition.id} is already registered" }
        require(definition.minSize.width > 0 && definition.minSize.height > 0) { "${definition.id}: minimum size must be positive" }
        return TileRegistry(byId + (definition.id to definition))
    }

    companion object {
        val EMPTY: TileRegistry = TileRegistry(emptyMap())

        fun of(definitions: List<TileDefinition>): TileRegistry = definitions.fold(EMPTY) { r, d -> r.with(d) }
    }
}
