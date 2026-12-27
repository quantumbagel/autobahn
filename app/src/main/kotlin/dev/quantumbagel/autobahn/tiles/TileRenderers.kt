// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import dev.quantumbagel.autobahn.app.TileGuard
import dev.quantumbagel.autobahn.core.screen.PaneId

/** What a tile renderer gets: its pane, its config and the room it has, in the display profile's dp. */
@Immutable
data class TileContext(
    val pane: PaneId,
    val tileId: String,
    val config: Map<String, String>,
    val widthDp: Float,
    val heightDp: Float,
    val iconScale: Float,
)

/** Something to choose about a tile: the [key] of its config it sets, and the values that can have. */
@Immutable
data class TileSetting(val key: String, val title: String, val options: List<TileOption>)

/** [value] as it is stored, and in words. [detail]: a word about choosing it now. */
@Immutable
data class TileOption(val value: String, val label: String, val detail: String? = null)

/**
 * Draws one of Autobahn's own tiles. Taps are not handled here: the whole pane is the tap target and the tap runs the
 * tile's `:core` handler (`TileDefinition.onTap`) through the headless path, the same one the car uses.
 */
interface TileRenderer {
    @get:StringRes
    val title: Int

    /** False for a tile that only explains it arrives later; the picker lists those apart. */
    val ready: Boolean get() = true

    /** Whether [settings] has anything, for a menu that offers them. */
    val configurable: Boolean get() = false

    /** What a person can choose about this tile, offered when it is picked and from its window's menu, on any display. */
    @Composable
    fun settings(): List<TileSetting> = emptyList()

    @Composable
    fun Content(context: TileContext)
}

/**
 * Tile id to renderer. Adding a tile is one `:core` `TileDefinition` in the tile registry plus one entry here, both
 * made where the app container is built; the dashboard, the picker and the settings preview need no change.
 */
class TileRenderers private constructor(
    private val byId: Map<String, TileRenderer>,
    private val fallback: TileRenderer,
) {
    operator fun get(tileId: String): TileRenderer = byId[tileId] ?: fallback

    /** What pressing the window of a stopped tile does instead of what the tile would; null for one that is drawn as usual. */
    @Composable
    internal fun retryOf(tileId: String): (() -> Unit)? = (byId[tileId] as? GuardedTile)?.retry()

    fun isReady(tileId: String): Boolean = byId[tileId]?.ready == true

    fun isRegistered(tileId: String): Boolean = tileId in byId

    fun with(tileId: String, renderer: TileRenderer): TileRenderers {
        require(tileId !in byId) { "a renderer for $tileId is already registered" }
        return TileRenderers(byId + (tileId to renderer), fallback)
    }

    /** The same tiles, each drawn only while [guard] lets it. */
    fun guardedBy(guard: TileGuard): TileRenderers {
        guard.owners = byId.mapValues { (_, renderer) -> renderer.javaClass.name }
        return TileRenderers(byId.mapValues { (id, renderer) -> GuardedTile(id, renderer, guard) }, fallback)
    }

    companion object {
        fun of(fallback: TileRenderer, vararg renderers: Pair<String, TileRenderer>): TileRenderers =
            renderers.fold(TileRenderers(emptyMap(), fallback)) { acc, (id, r) -> acc.with(id, r) }
    }
}
