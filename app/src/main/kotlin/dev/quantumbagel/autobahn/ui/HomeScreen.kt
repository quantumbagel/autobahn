// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column

import androidx.compose.foundation.layout.fillMaxHeight

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.DockPosition

import dev.quantumbagel.autobahn.display.HomeSystemBars

import dev.quantumbagel.autobahn.home.ArrangeTarget
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DashboardSurface
import dev.quantumbagel.autobahn.render.EditBarInset
import dev.quantumbagel.autobahn.render.RailToolArea
import dev.quantumbagel.autobahn.render.railToolArea
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.ModeState
import kotlin.math.roundToInt

/**
 * Local Home: the dashboard renderer at this window's size (or a forced preset, letterboxed), the edit bar while
 * editing, the sheets and Talk. Everything that appears over the dashboard stays beside the rail, never over it, so
 * Home, Back and the microphone indicator are always there. Before the saved layout has been read only the
 * background is drawn.
 */
@Composable
fun HomeScreen(
    ui: HomeUiState,
    container: AppContainer,
    palette: Palette,
    forcedProfile: DisplayProfile?,
    onOpenSettings: () -> Unit,
    onOpenAppWindows: () -> Unit,
) {
    val send: (HomeIntent) -> Unit = remember(container) { { container.controller.onIntent(it) } }
    val talkOpen by container.assistant.openOn.collectAsStateWithLifecycle()
    val frame = workspaceFrame(container, ui, false, talkOpen == TalkSurfaceKind.PHONE, send)
    val onIntent = frame.send
    val chrome by frame.prefs.chrome.collectAsStateWithLifecycle()
    HomeSystemBars(chrome)
    // A transient Android swipe should not resize every hosted display.
    var safe = WindowInsets.displayCutout.union(WindowInsets.captionBar)
    if (!chrome.hideStatus) safe = safe.union(WindowInsets.statusBars)
    if (!chrome.hideNavigation) safe = safe.union(WindowInsets.navigationBars)
    Box(Modifier.fillMaxSize().background(palette.background.toColor())) {
        // Inside the system bars and the cutout, but not the on-screen keyboard: the keyboard lies over the dashboard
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
            // Arranging for a car: drawn at that car's preset, letterboxed; the controller plans edits on it.
            val editing = ui.editingOn(onCar = false)
            val shown = ui.arranging.profile?.takeIf { editing } ?: profile
            val solved = remember(doc, shown) { container.solver.solve(doc, shown) }

            val appWindows by container.windows.mode.collectAsStateWithLifecycle()
            val receiver by container.car.state.collectAsStateWithLifecycle()
            val destination = stringResource(
                if (receiver.simulated) R.string.app_pane_simulator else R.string.app_pane_elsewhere,
            )
            // How the surface is scaled into this window (1 unless a preset is letterboxed), and so where its rail is.
            val scale = minOf(maxWidth.value / shown.widthDp.toFloat(), maxHeight.value / shown.heightDp.toFloat())
                .takeIf { it.isFinite() && it > 0f } ?: 1f
            val rail = if (frame.hideRail) RailEdge() else railEdge(solved, scale, maxWidth, maxHeight)
            val barAtTop = solved.rail.dock == DockPosition.BOTTOM
            val tools = if (editing) railToolArea(solved.rail, scale)?.takeIf { it.fitsTools(Dash.TARGET) } else null
            CompositionLocalProvider(LocalWorkspace provides frame) {
                DashboardSurface(
                    // While the car display runs the apps, the phone says where they are.
                    state = DashboardState(
                        doc, palette, editing, ui.swapSource.takeIf { editing },
                        ui.appContext(onPhone = true).copy(elsewhereLabel = destination),
                        rail = ui.railStatus(talkOpen == TalkSurfaceKind.PHONE),
                        editBar = if (editing && tools == null) EditBarInset(barAtTop, EDIT_BAR_ROOM.value / scale) else null,
                        resizable = !ui.editing && !ui.drive.homeRestricted && ui.displayProblems.isEmpty(),
                        motionAllowed = true,
                        editingFor = ui.arranging.target.takeIf { editing && it != ArrangeTarget.THIS_PHONE }
                            ?.let { stringResource(R.string.edit_hint_display, stringResource(targetLabel(it))) },
                    ),
                    profile = shown,
                    environment = container.environment,
                    onIntent = onIntent,
                    modifier = Modifier.fillMaxSize(),
                    railTools = if (tools != null) { area -> RailEditTools(ui, onIntent, area) } else null,
                )
                val exit = rememberSheetExit()
                CompositionLocalProvider(
                    LocalRailEdge provides rail,
                    LocalDashSurface provides DashSurface.PHONE,
                    LocalSheetExit provides exit,
                ) {
                    val sheet = ui.sheetFor(onCar = false)
                    val talking = talkOpen == TalkSurfaceKind.PHONE
                    val misfit = !editing && ui.displayProblems.isNotEmpty() && !frame.workspace.center
                    Box(Modifier.fillMaxSize().padding(rail.room())) {

                        if (editing) {
                            if (tools == null) EditBar(ui, onIntent, atTop = barAtTop, onPhone = true)
                        } else if (misfit) {
                            DoesNotFit(ui.displayProblems.first(), onIntent, atTop = barAtTop)
                        }
                    }
                    // Over what was under the sheet, and under what comes after it.
                    LeavingSheet(exit, sheet, frame)
                    Box(Modifier.fillMaxSize().padding(rail.room())) {
                        if (!editing && !misfit && sheet == null && !talking) {
                            WorkspaceAlerts(container, frame, ui.drive.homeRestricted)
                        }
                    }
                    HomeSheet(
                        ui,
                        remember(container, shown, appWindows is ModeState.On) {
                            container.sheetEnvironment(shown, appWindows is ModeState.On, onCar = false)
                        },
                        onIntent, onOpenSettings,
                        appWindows = appWindows, onOpenAppWindows = onOpenAppWindows,
                    )

                    TalkOverlay(container, TalkSurfaceKind.PHONE, onOpenSettings = onOpenSettings)
                    if (frame.hideRail) RailReveal(solved.rail.dock) { frame.workspace.reveal = true }
                    RoadOverlay(container, frame.front?.pkg)
                }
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
        DockPosition.TOP, DockPosition.BOTTOM -> padY + r.height.toFloat() * scale
    }
    return RailEdge(solved.rail.dock, thickness.dp)
}



/** The room the edit bar takes at its edge of the content, margin included; window controls keep clear of it. */
internal val EDIT_BAR_ROOM: Dp = 92.dp

internal fun RailToolArea.fitsTools(target: Dp): Boolean =
    if (vertical) height >= target * 3 && width >= target else width >= target * 3 && height >= target

/** Reuse the pins' space, not the panes' height. Status, Back and Home never move. */
@Composable
internal fun RailEditTools(ui: HomeUiState, send: (HomeIntent) -> Unit, area: RailToolArea) {
    val ink = LocalPalette.current.onRail.toColor()
    val extent = minOf(if (area.vertical) area.height / 3 else area.width / 3, 88.dp)
    val named = minOf(extent, if (area.vertical) area.width else area.height) >= 64.dp
    if (area.vertical) Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        EditTools(ui, send, ink, named, Modifier.fillMaxWidth().size(extent))
    } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
        EditTools(ui, send, ink, named, Modifier.fillMaxHeight().size(extent))
    }
}

/**
 * Undo, Tools and Done, the same three on the rail and in [EditBar]. What is about the layout as a whole is behind Tools,
 * what is about one window is in that window's menu. [each] is the size of one, [named] whether its name is drawn.
 */
@Composable
private fun EditTools(ui: HomeUiState, send: (HomeIntent) -> Unit, ink: Color, named: Boolean, each: Modifier) {
    EditTool(R.drawable.ic_undo, stringResource(R.string.action_undo), ink, named, each, enabled = ui.undoAvailable) {
        send(EditIntent.Undo)
    }
    EditTool(
        R.drawable.ic_more, stringResource(R.string.edit_tools), ink, named, each,
        shown = stringResource(R.string.edit_tools_short),
    ) { send(ShellIntent.OpenSheet(Sheet.EditTools)) }
    EditTool(R.drawable.ic_check, stringResource(R.string.action_done), ink, named, each, main = true) {
        send(ShellIntent.ExitEdit)
    }
}

@Composable
private fun EditTool(
    @DrawableRes icon: Int, label: String, ink: Color, named: Boolean, modifier: Modifier, shown: String = label,
    enabled: Boolean = true, main: Boolean = false, action: () -> Unit,
) {
    val palette = LocalPalette.current
    val color = (if (main) palette.onAccent.toColor() else ink).copy(alpha = if (enabled) 1f else 0.4f)
    Box(
        modifier.clip(Dash.control).clickable(enabled = enabled, role = Role.Button, onClick = action)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxSize().padding(4.dp).clip(Dash.control)
                .then(if (main) Modifier.background(palette.accent.toColor()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = color)
            if (named) {
                // The line follows the size the text ends up with, or a large text size would never fit.
                val style = MaterialTheme.typography.labelLarge.copy(lineHeight = TextUnit.Unspecified)
                Text(
                    shown, color = color, style = style, maxLines = 1,
                    // As large as there is room for: a name that is cut off is no name.
                    autoSize = TextAutoSize.StepBased(8.sp, style.fontSize),
                )
            }
        }
    }
}

/**
 * The layout does not fit this display (a rotation, a smaller window, an imported layout): `:core`'s sentence and the
 * way out. It does not cover the windows' controls and does not move them.
 */
@Composable
internal fun BoxScope.DoesNotFit(problem: String, onIntent: (HomeIntent) -> Unit, atTop: Boolean) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
            .padding(Dash.space2)
            .widthIn(max = Dash.pageWidth)
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .padding(start = Dash.space4, end = Dash.space2, top = Dash.space1, bottom = Dash.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_warning), contentDescription = null,
            tint = palette.warning.toColor(), modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(Dash.space3))
        Text(
            stringResource(R.string.display_too_small, problem),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.onSurface.toColor(),
            maxLines = 2 * labelLines(),
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(Dash.space2))
        SecondaryButton(stringResource(R.string.display_too_small_edit), { onIntent(ShellIntent.EnterEdit) })
    }
}

/**
 * [EditTools] where the rail has no room for them: a bar along the edge of the content away from the rail's, in the room
 * [EDIT_BAR_ROOM] keeps clear of the windows' own controls. The same bar is drawn on the phone and in the car picture
 * ([onPhone] false: car-size targets).
 */
@Composable
internal fun BoxScope.EditBar(ui: HomeUiState, onIntent: (HomeIntent) -> Unit, atTop: Boolean, onPhone: Boolean) {
    val palette = LocalPalette.current
    BoxWithConstraints(
        Modifier.align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter).fillMaxWidth().padding(Dash.space2),
        contentAlignment = Alignment.Center,
    ) {
        val width = minOf((maxWidth - Dash.space1 * 2) / 3, 120.dp)
        Row(Modifier.clip(Dash.control).background(palette.surfaceRaised.toColor()).padding(Dash.space1)) {
            EditTools(
                ui, onIntent, palette.onSurface.toColor(), named = true,
                // A name under its icon needs a little more than the least target.
                Modifier.size(width, (if (onPhone) Dash.TARGET else Dash.CAR_TARGET) + Dash.space1),
            )
        }
    }
}
