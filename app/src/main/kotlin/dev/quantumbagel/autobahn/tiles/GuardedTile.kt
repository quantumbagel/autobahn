// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.TileGuard

/** Draws [inner] unless it took Autobahn down before; then it says so, and pressing its window tries it again ([retry]). */
internal class GuardedTile(
    private val id: String,
    private val inner: TileRenderer,
    private val guard: TileGuard,
) : TileRenderer {
    override val title: Int get() = inner.title
    override val ready: Boolean get() = inner.ready
    override val configurable: Boolean get() = inner.configurable

    @Composable
    override fun settings(): List<TileSetting> = inner.settings()

    @Composable
    override fun Content(context: TileContext) {
        if (retry() != null) {
            // "Vehicle stopped" would be about the car. In a small window what to do comes before what happened.
            val scale = LocalDensity.current.fontScale
            val roomy = context.widthDp >= 280f * scale && context.heightDp >= 200f * scale
            ExplainedPane(
                stringResource(R.string.tile_failed, stringResource(title)),
                stringResource(if (roomy) R.string.tile_stopped_body else R.string.tile_failed_retry),
            )
        } else {
            guard.enter(id)
            inner.Content(context)
            guard.leave(id)
        }
    }

    /** Tries the tile again; null while it is drawn as usual. */
    @Composable
    fun retry(): (() -> Unit)? {
        val stopped by guard.stopped.collectAsState()
        return if (id in stopped) ({ guard.retry(id) }) else null
    }
}
