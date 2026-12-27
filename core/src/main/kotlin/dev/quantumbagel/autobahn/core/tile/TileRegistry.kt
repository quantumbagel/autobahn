// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.tile

import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLimits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A tap on a tile pane, in dp relative to the pane's top-left corner. [widthDp] and [heightDp] are the pane's size on
 * the display the tap came from, so a tile with several controls can tell which one was hit at any size (0 when the
 * caller did not say; `HeadlessDashboard` always does).
 */
data class TileTap(
    val pane: PaneId,
    val config: Map<String, String>,
    val xDp: Double,
    val yDp: Double,
    val widthDp: Double = 0.0,
    val heightDp: Double = 0.0,
)

/** What a tile's tap handler did. */
sealed interface TapEffect {
    data object None : TapEffect

    data class Changed(val description: String) : TapEffect
}

/**
 * Everything the solver, fit validation, the edit pipeline's driving check and the headless dashboard need to know
 * about one of Autobahn's own tiles. Adding a tile means implementing this and registering it; nothing else changes.
 *
 * @property minSize the least room the tile is legible in, at text scale 1 (fit validation scales it).
 * @property distracting true when the tile needs the driver's attention (browsing, reading lists); it can then only
 *   be put on screen when the car is verified parked or off-trip.
 */
interface TileDefinition {
    val id: String
    val title: String
    val minSize: DpSize
    val distracting: Boolean
    val defaultConfig: Map<String, String>

    fun onTap(tap: TileTap): TapEffect = TapEffect.None
}

/** A tile with no tap behaviour of its own. */
data class SimpleTile(
    override val id: String,
    override val title: String,
    override val minSize: DpSize,
    override val distracting: Boolean = false,
    override val defaultConfig: Map<String, String> = emptyMap(),
) : TileDefinition

/**
 * Counts per pane, observable. Lives outside the document: a count is runtime state, not layout. One instance per
 * dashboard; there is no global.
 */
class CounterState {
    private val counts = MutableStateFlow<Map<PaneId, Long>>(emptyMap())

    val all: StateFlow<Map<PaneId, Long>> = counts.asStateFlow()

    fun count(pane: PaneId): Long = counts.value[pane] ?: 0L

    fun increment(pane: PaneId): Long {
        counts.update { it + (pane to ((it[pane] ?: 0L) + 1)) }
        return count(pane)
    }
}

/** The test counter: its whole surface is one tap target that adds one to this pane's count. */
class CounterTile(val state: CounterState) : TileDefinition {
    override val id: String get() = BuiltInTiles.COUNTER
    override val title: String get() = "Counter"
    override val minSize: DpSize get() = DpSize(120.0, 120.0)
    override val distracting: Boolean get() = false
    override val defaultConfig: Map<String, String> get() = emptyMap()

    override fun onTap(tap: TileTap): TapEffect = TapEffect.Changed("count ${state.increment(tap.pane)}")
}

/** The tiles Autobahn ships, by id. */
object BuiltInTiles {
    const val CLOCK: String = "clock"
    const val COUNTER: String = "counter"
    const val TRIP: String = "trip"
    const val MEDIA: String = "media"
    const val PLACES: String = "places"
    const val VEHICLE: String = "vehicle"

    /**
     * The tiles that are built and work today. Trip, media and places are registered (so documents that name them are
     * valid) but a host may not render them yet; defaults are made only of these. Grows as tiles are finished.
     */
    val BUILT: Set<String> = setOf(CLOCK, COUNTER, VEHICLE)

    fun definitions(counters: CounterState): List<TileDefinition> = listOf(
        SimpleTile(CLOCK, "Clock", DpSize(160.0, 120.0), defaultConfig = mapOf("format" to "system")),
        CounterTile(counters),
        SimpleTile(TRIP, "Trip", DpSize(200.0, 140.0)),
        SimpleTile(MEDIA, "Media", DpSize(240.0, 140.0)),
        SimpleTile(PLACES, "Navigation", DpSize(280.0, 200.0), distracting = true),
        SimpleTile(VEHICLE, "Vehicle", DpSize(160.0, 120.0), defaultConfig = mapOf("reading" to "speed")),
    )
}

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

        fun builtIn(counters: CounterState = CounterState()): TileRegistry = of(BuiltInTiles.definitions(counters))
    }
}
