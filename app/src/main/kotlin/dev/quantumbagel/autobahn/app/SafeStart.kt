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
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.tile.SimpleTile
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.OwnTile
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton

/**
 * Home after two failed starts in a row: one window that says what happened and how to go back. It is held in memory
 * only, so the saved windows are neither read nor written.
 */
object SafeStart {
    const val TILE_ID: String = "safe_start"

    /** [startNormally] restarts Autobahn, which would end the car's picture. */
    fun tile(startNormally: () -> Unit, report: () -> Unit): OwnTile =
        OwnTile(SimpleTile(TILE_ID, "Safe start", DpSize(200.0, 140.0)), R.string.safe_start_title) { SafeStartNotice(startNormally, report) }

    fun layout(): ScreenDocument {
        val note = Pane(PaneId("p1"), PaneContent.Tile(TILE_ID))
        val leaf = LayoutNode.Leaf(note.id)
        return ScreenDocument(revision = 1, layout = ScreenLayout(listOf(note), wide = leaf, portrait = leaf), rail = RailConfig(autoDock = true))
    }

    /** What these pages change or show is left out of a safe start, so they explain that instead. */
    fun leavesOut(page: SettingsPage): Boolean = when (page) {
        SettingsPage.SETUP, SettingsPage.APP_WINDOWS, SettingsPage.ASSISTANT,
        SettingsPage.AUTOMATIONS, SettingsPage.AUTOMATION_EDITOR -> true

        else -> false
    }
}

/** What the window says. */
@Composable
private fun SafeStartNotice(startNormally: () -> Unit, report: () -> Unit) {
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
        SafeStartPage(startNormally, report, R.string.safe_start_body)
    }
}

/** Home shows the full explanation. Disabled pages just say why they're unavailable. */
@Composable
fun SafeStartPage(startNormally: () -> Unit, report: () -> Unit, message: Int = R.string.safe_start_page) {
    val muted = LocalPalette.current.onSurfaceMuted.toColor()
    val style = MaterialTheme.typography.bodyLarge
    Text(stringResource(message), style = style, color = muted)
    if (LocalDashSurface.current == DashSurface.CAR) {
        Text(stringResource(R.string.safe_start_on_phone), style = style, color = muted)
    } else {
        Text(stringResource(R.string.safe_start_back), style = style, color = muted)
        PrimaryButton(stringResource(R.string.safe_start_normally), startNormally)
        SecondaryButton(stringResource(R.string.report_title), report)
    }
}
