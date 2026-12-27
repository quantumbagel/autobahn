// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable

import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.RailConfig
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.render.DashboardPreview
import dev.quantumbagel.autobahn.render.previewContent
import dev.quantumbagel.autobahn.render.previewScale

import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.surfaceStill

/** The choices in the order they are listed; null is Automatic (each display's shape decides). */
internal val RAIL_POSITIONS: List<DockPosition?> = listOf(null) + DockPosition.entries

/** The chosen edge, or null while nobody has chosen one. */
internal val RailConfig.position: DockPosition? get() = dock.takeUnless { autoDock }

internal fun railIntent(position: DockPosition?): EditIntent =
    if (position == null) EditIntent.UseDefaultDock else EditIntent.SetDock(position)

@StringRes
internal fun railPositionLabel(position: DockPosition?): Int = when (position) {
    null -> R.string.dock_auto
    DockPosition.START -> R.string.dock_start
    DockPosition.END -> R.string.dock_end
    DockPosition.TOP -> R.string.dock_top
    DockPosition.BOTTOM -> R.string.dock_bottom
}

/** The display a preview draws: this device, or with [car] the connected car's own, else the reference car. */
internal fun miniatureProfile(car: Boolean, device: DisplayProfile, connected: DisplayProfile?): DisplayProfile =
    if (car) connected ?: DisplayProfiles.WIDE_CAR else device

/** Small enough that the rows under it stay on the first screen; a tall display gets the height, a wide one the width. */
internal fun DisplayProfile.miniatureScale(room: Dp): Float =
    previewScale(minOf(room, 320.dp), if (isPortrait) 216.dp else 160.dp)

/**
 * This device's dashboard as it is now, small: the solver's own rectangles for the live layout, rail and theme, so a
 * change below it shows here as it will on Home. Never a car's shape: each car has a layout and a rail of its own, which
 * nothing here changes. A picture, not a control.
 */
@Composable
internal fun DashboardMiniature(ui: HomeUiState, container: AppContainer) {
    val doc = ui.document ?: return
    val profile = ui.profile
    val model = remember(doc, profile) { container.environment.mapper.build(doc, profile) }
    val content = previewContent(doc.rail, container.clockService.reading, container.images, container.tiles)
    val described = stringResource(R.string.settings_miniature, stringResource(railPositionLabel(model.rail.dock)))
    val settled = arrival(model.rail.dock, surfaceStill(), millis = 140)
    val palette = LocalPalette.current
    // The miniature's windows and the surrounding page can be the same tone.
    val edge = Modifier.border(1.dp, palette.outline.toColor(), RoundedCornerShape(Dash.windowCorner))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = Dash.space2), contentAlignment = Alignment.Center) {
        val scale = profile.miniatureScale(maxWidth)
        Box(
            Modifier
                .semantics { contentDescription = described }
                .graphicsLayer { alpha = 0.6f + 0.4f * settled() }
                .then(edge),
        ) {
            DashboardPreview(model, content, scale, backdrop = container.images)
        }
    }
}

/** Which edge the rail is on, with the dashboard above the choices showing each one as it is picked. */
@Composable
internal fun RailPositionPage(ui: HomeUiState, container: AppContainer, onIntent: (HomeIntent) -> Unit) {
    val doc = ui.document ?: return
    if (container.safeStart) Body(stringResource(R.string.settings_safe_start_temporary))
    DashboardMiniature(ui, container)
    SettingsGroup(Modifier.selectableGroup()) {
        RAIL_POSITIONS.forEach { position ->
            ChoiceRow(
                stringResource(railPositionLabel(position)), selected = position == doc.rail.position,
                detail = if (position == null) stringResource(R.string.settings_rail_auto_detail) else null,
            ) {
                onIntent(railIntent(position))
            }
        }
    }
    if (container.prefs.startChoice == StartChoice.CAR_SCREEN) Body(stringResource(R.string.settings_rail_car), muted = true)
}
