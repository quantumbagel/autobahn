// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.display.HidesSystemBars
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.edgePlaces
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.roundToInt

/**
 * The dashboard on this phone or tablet: its desk at this window's size (or a forced preset, letterboxed), with the pages that come out of
 * its edge and the few questions over it. Before the saved windows have been read only the background is drawn.
 */
@Composable
fun HomeScreen(
    ui: HomeUiState,
    container: AppContainer,
    palette: Palette,
    forcedProfile: DisplayProfile?,
    onOpenSettings: () -> Unit,
    onOpenCompanion: () -> Unit = onOpenSettings,
) {
    val send: (HomeIntent) -> Unit = remember(container) { { container.controller.onIntent(it) } }
    // Declared first, so it is asked last: Android's Back goes to the app that was touched last when nothing of ours is over it.
    BackHandler(ui.backApp != null || ui.returnSet != null || ui.document?.fullscreen != null) { send(ShellIntent.Back) }
    val talkOpen by container.assistant.openOn.collectAsStateWithLifecycle()
    val frame = workspaceFrame(container, ui, false, talkOpen == TalkSurfaceKind.PHONE, send)
    val onIntent = frame.send
    HidesSystemBars()
    // Without Android's bars: the swipe that shows them for a moment should not resize every hosted display.
    val safe = WindowInsets.displayCutout.union(WindowInsets.captionBar)
    Box(Modifier.fillMaxSize().background(palette.background.toColor())) {
        // Inside the cutout, but not the on-screen keyboard: the keyboard lies over the dashboard
        // (a sheet or Talk keeps itself above it); it must not shrink the windows, and with them the apps in them.
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(safe),
        ) {
            val density = LocalDensity.current.density
            val name = stringResource(R.string.profile_this_device)
            val w = maxOf(1, constraints.maxWidth)
            val h = maxOf(1, constraints.maxHeight)
            val device = remember(w, h, density, name) {
                DisplayProfile(name, w, h, maxOf(1, (density * 160f).roundToInt()))
            }
            val profile = forcedProfile ?: device
            LaunchedEffect(profile) { onIntent(ShellIntent.ProfileChanged(profile)) }
            val doc = ui.document ?: return@BoxWithConstraints
            val solved = remember(doc, profile) { container.solver.solve(doc, profile) }
            val receiver by container.car.state.collectAsStateWithLifecycle()
            val destination = stringResource(
                if (receiver.simulated) R.string.app_pane_simulator else R.string.app_pane_elsewhere,
            )
            // How the surface is scaled into this window (1 unless a preset is letterboxed), and so where its edge is.
            val scale = minOf(maxWidth.value / profile.widthDp.toFloat(), maxHeight.value / profile.heightDp.toFloat())
                .takeIf { it.isFinite() && it > 0f } ?: 1f
            val talking = talkOpen == TalkSurfaceKind.PHONE
            CompositionLocalProvider(
                LocalWorkspace provides frame, LocalRailEdge provides railEdge(solved, scale, maxWidth, maxHeight), LocalDashSurface provides DashSurface.PHONE,
            ) {
                DeskHost(
                    container, ui, frame,
                    // While the car display runs the apps, the phone says where they are.
                    DashboardState(doc, palette, ui.appContext(onPhone = true).copy(elsewhereLabel = destination)),
                    profile, talking, Modifier.fillMaxSize(), onOpenCompanion, onOpenSettings,
                )
                RanCard(container, ui, frame.workspace, talking)
                if (ui.sheetFor(onCar = false) == null && !talking) Box(Modifier.fillMaxSize().padding(LocalRailEdge.current.room())) {
                    WorkspaceAlerts(container, frame)
                }
                HomeSheet(ui, onIntent, container.mediaFeed, onCar = false)
                TalkOverlay(container, TalkSurfaceKind.PHONE, onOpenSettings = onOpenSettings)
                RoadOverlay(container)
            }
        }
    }
}

/** Where the rail of [solved] is in a window that shows the surface scaled by [scale] and centred. */
internal fun railEdge(solved: SolvedLayout, scale: Float, width: Dp, height: Dp): RailEdge {
    val padX = ((width.value - solved.profile.widthDp.toFloat() * scale) / 2f).coerceAtLeast(0f)
    val padY = ((height.value - solved.profile.heightDp.toFloat() * scale) / 2f).coerceAtLeast(0f)
    val r = solved.rail.boundsDp
    val thickness = when (solved.rail.dock) {
        DockPosition.START, DockPosition.END -> padX + r.width.toFloat() * scale
        DockPosition.BOTTOM -> padY + r.height.toFloat() * scale
    }
    val upright = solved.rail.dock != DockPosition.BOTTOM
    val middle = edgePlaces(r, upright).mapValues { (_, at) ->
        ((if (upright) padY else padX) + (if (upright) at.y + at.height / 2 else at.x + at.width / 2).toFloat() * scale).dp
    }
    return RailEdge(solved.rail.dock, thickness.dp, middle)
}
