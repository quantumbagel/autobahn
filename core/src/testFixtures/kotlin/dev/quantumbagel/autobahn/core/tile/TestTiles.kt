// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.tile

import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Counts per pane, observable. Lives outside the document: a count is runtime state, not layout. */
class CounterState {
    private val counts = MutableStateFlow<Map<PaneId, Long>>(emptyMap())

    val all: StateFlow<Map<PaneId, Long>> = counts.asStateFlow()

    fun count(pane: PaneId): Long = counts.value[pane] ?: 0L

    fun increment(pane: PaneId): Long {
        counts.update { it + (pane to ((it[pane] ?: 0L) + 1)) }
        return count(pane)
    }
}

/** Its whole surface is one tap target that adds one to this pane's count. */
class CounterTile(val state: CounterState) : TileDefinition {
    override val id: String get() = "counter"
    override val title: String get() = "Counter"
    override val minSize: DpSize get() = DpSize(120.0, 120.0)

    override fun onTap(pane: PaneId): TapEffect = TapEffect.Changed("count ${state.increment(pane)}")
}

/** Windows for tests that need some and don't care which: they need no app, and the counter answers a tap. */
object TestTiles {
    fun registry(counters: CounterState = CounterState()): TileRegistry = TileRegistry.of(
        listOf(
            SimpleTile("clock", "Clock", DpSize(160.0, 120.0)),
            CounterTile(counters),
            SimpleTile("trip", "Trip", DpSize(200.0, 140.0)),
            SimpleTile("media", "Media", DpSize(240.0, 140.0)),
            SimpleTile("places", "Navigation", DpSize(280.0, 200.0)),
            SimpleTile("vehicle", "Vehicle", DpSize(160.0, 120.0)),
        ),
    )

    /** The clock, the counter and the vehicle tile, arranged for every display shape so that they fit all reference displays. */
    fun screen(): ScreenDocument {
        val panes = listOf("clock", "counter", "vehicle").mapIndexed { i, id -> Pane(PaneId("p${i + 1}"), PaneContent.Tile(id)) }
        val leaf = panes.map { LayoutNode.Leaf(it.id) }
        val layout = ScreenLayout(
            panes,
            wide = LayoutNode.Split(Axis.ROW, listOf(leaf[0], LayoutNode.Split(Axis.COLUMN, leaf.drop(1)))),
            compact = LayoutNode.Split(Axis.COLUMN, listOf(LayoutNode.Split(Axis.ROW, leaf.take(2)), leaf[2])),
            portrait = LayoutNode.Split(Axis.COLUMN, leaf),
        )
        return ScreenDocument(revision = 1, layout = layout, rail = RailConfig(autoDock = true))
    }
}
