// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import dev.quantumbagel.autobahn.core.tile.SimpleTile
import dev.quantumbagel.autobahn.core.tile.TileDefinition
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderer
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.PrimaryButton

/**
 * Home after two failed starts in a row: the clock and a window that says what happened and how to go back. It is held
 * in memory only, so the saved layouts are neither read nor written.
 */
object SafeStart {
    const val TILE_ID: String = "safe_start"

    val tile: TileDefinition = SimpleTile(TILE_ID, "Safe start", DpSize(200.0, 140.0))

    fun layout(): ScreenDocument {
        val clock = Pane(PaneId("p1"), PaneContent.Tile(BuiltInTiles.CLOCK, mapOf("format" to "system")))
        val note = Pane(PaneId("p2"), PaneContent.Tile(TILE_ID, emptyMap()))
        val leaves = listOf(LayoutNode.Leaf(clock.id), LayoutNode.Leaf(note.id))
        val layout = ScreenLayout(
            listOf(clock, note),
            wide = LayoutNode.Split(Axis.ROW, leaves),
            portrait = LayoutNode.Split(Axis.COLUMN, leaves),
        )
        return ScreenDocument(revision = 1, layout = layout, rail = RailConfig(autoDock = true))
    }

    /** What these pages change or show is left out of a safe start, so they explain that instead. */
    fun leavesOut(page: SettingsPage): Boolean = when (page) {
        SettingsPage.SETUP, SettingsPage.LAYOUTS, SettingsPage.APP_WINDOWS, SettingsPage.ASSISTANT,
        SettingsPage.AUTOMATIONS, SettingsPage.AUTOMATION_EDITOR, SettingsPage.BACKUP -> true

        else -> false
    }
}

/** The window that explains a safe start. The way back restarts Autobahn, which would end the car's picture. */
class SafeStartTileRenderer(private val startNormally: () -> Unit) : TileRenderer {
    override val title: Int get() = R.string.safe_start_title

    @Composable
    override fun Content(context: TileContext) {
        val palette = LocalPalette.current
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dash.space4),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(Dash.space3, Alignment.CenterVertically),
        ) {
            Text(
                stringResource(R.string.safe_start_title),
                style = MaterialTheme.typography.titleLarge,
                color = palette.onSurface.toColor(),
                modifier = Modifier.semantics { heading() },
            )
            SafeStartPage(startNormally, R.string.safe_start_body)
        }
    }
}

/** Health shows the full explanation. Disabled pages just say why they're unavailable. */
@Composable
fun SafeStartPage(startNormally: () -> Unit, message: Int = R.string.safe_start_page) {
    val muted = LocalPalette.current.onSurfaceMuted.toColor()
    val style = MaterialTheme.typography.bodyLarge
    Text(stringResource(message), style = style, color = muted)
    if (LocalDashSurface.current == DashSurface.CAR) {
        Text(stringResource(R.string.safe_start_on_phone), style = style, color = muted)
    } else {
        Text(stringResource(R.string.safe_start_back), style = style, color = muted)
        PrimaryButton(stringResource(R.string.safe_start_normally), startNormally)
    }
}
