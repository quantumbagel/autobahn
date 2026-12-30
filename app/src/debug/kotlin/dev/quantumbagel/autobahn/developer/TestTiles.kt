// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.SimpleTile
import dev.quantumbagel.autobahn.core.tile.TapEffect
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.render.OwnTile
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * Three windows for the acceptance tests, which need some that draw and answer a press without an app or a helper. People
 * get none of them. Their ids are new, so that what is left of an earlier version's widgets is dropped here too.
 */
class TestTiles {
    private val counts = MutableStateFlow<Map<PaneId, Long>>(emptyMap())

    /** The presses of the counter in [pane]. */
    fun count(pane: PaneId): Long = counts.value[pane] ?: 0L

    private val counter = object : TileDefinition by SimpleTile(COUNTER, "Counter", LEAST) {
        override fun onTap(pane: PaneId): TapEffect =
            TapEffect.Changed("count ${counts.updateAndGet { it + (pane to (it[pane] ?: 0L) + 1) }[pane]}")
    }

    val all: List<OwnTile> = listOf(
        OwnTile(SimpleTile(FIRST, "First", LEAST), R.string.test_tile_first) { Words(stringResource(R.string.test_tile_first)) },
        OwnTile(counter, R.string.test_tile_counter) { pane ->
            val now by counts.collectAsState()
            Words("${now[pane] ?: 0L}")
        },
        OwnTile(SimpleTile(LAST, "Last", LEAST), R.string.test_tile_last) { Words(stringResource(R.string.test_tile_last)) },
    )

    @Composable
    private fun Words(text: String) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.displayMedium, color = LocalPalette.current.onSurface.toColor(), maxLines = 1)
    }

    companion object {
        const val FIRST: String = "test_first"
        const val COUNTER: String = "test_counter"
        const val LAST: String = "test_last"
        private val LEAST = DpSize(120.0, 120.0)

        /** The three side by side, the first with half of the room, so that they fit every reference display. */
        fun screen(): ScreenDocument {
            val panes = listOf(FIRST, COUNTER, LAST).mapIndexed { i, id -> Pane(PaneId("p${i + 1}"), PaneContent.Tile(id)) }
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
}
