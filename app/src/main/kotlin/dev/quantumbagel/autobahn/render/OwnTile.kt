// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.tile.TileDefinition

/**
 * A window Autobahn draws itself: the notice of a safe start, and what a debug build's tests look at. Windows are apps,
 * so nothing offers one of these. A press anywhere in it goes to [definition], through `:core`.
 */
class OwnTile(val definition: TileDefinition, @param:StringRes val title: Int, val content: @Composable (PaneId) -> Unit)
