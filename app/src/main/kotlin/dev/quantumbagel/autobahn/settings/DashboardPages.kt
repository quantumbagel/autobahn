// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.DisplayShape
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DeskSurface
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle

/** Each `:core` display preset, drawn by the same renderer, with exact sizes and the layout's fit problems there. */
@Composable
internal fun PreviewPage(ui: HomeUiState, container: AppContainer, palette: Palette) {
    val doc = ui.document ?: return
    DisplayProfiles.ALL.forEach { profile ->
        val problems = remember(doc, profile) { container.fitValidator.validate(doc, listOf(profile)) }
        SectionTitle(stringResource(profileLabel(profile)))
        Body(
            stringResource(
                R.string.preview_dimensions,
                profile.widthPx,
                profile.heightPx,
                profile.densityDpi,
                formatDp(profile.widthDp),
                formatDp(profile.heightDp),
            ),
            muted = true,
        )
        val portrait = profile.shape == DisplayShape.PORTRAIT
        val frame = RoundedCornerShape(Dash.windowCorner)
        // The display's edge is told by tone: the surface around it, not an outline.
        Box(
            Modifier
                .fillMaxWidth(if (portrait) 0.5f else 1f)
                .clip(frame)
                .background(palette.surface.toColor())
                .padding(Dash.space2),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio((profile.widthDp / profile.heightDp).toFloat())
                    .clipToBounds(),
            ) {
                DeskSurface(
                    state = DashboardState(doc, palette),
                    profile = profile,
                    environment = container.environment,
                    onIntent = {},
                    modifier = Modifier.fillMaxSize(),
                    interactive = false,
                )
            }
        }
        if (problems.isEmpty()) {
            Body(stringResource(R.string.preview_fits), muted = true)
        } else {
            problems.forEach { problem ->
                Text(
                    problem.detail,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.warning.toColor(),
                )
            }
        }
    }
}
