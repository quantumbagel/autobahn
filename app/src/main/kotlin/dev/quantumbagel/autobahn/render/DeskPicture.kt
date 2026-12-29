// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.theme.Palette

/** The scale at which a whole display fits in [width] by [height]. */
internal fun DisplayProfile.pictureScale(width: Dp, height: Dp): Float =
    minOf(width.value / widthDp.toFloat(), height.value / heightDp.toFloat()).takeIf { it.isFinite() && it > 0f } ?: 0.1f

/** [doc] on [profile], small, by the same renderer as the display itself. A picture, not a control: its apps don't run. */
@Composable
internal fun DeskPicture(doc: ScreenDocument, profile: DisplayProfile, palette: Palette, environment: DashboardEnvironment, scale: Float, time: String?) =
    Box(Modifier.size((profile.widthDp * scale).toFloat().dp, (profile.heightDp * scale).toFloat().dp)) {
        DeskSurface(DashboardState(doc, palette), profile, environment, onIntent = {}, interactive = false, edge = EdgeState(time = time))
    }
