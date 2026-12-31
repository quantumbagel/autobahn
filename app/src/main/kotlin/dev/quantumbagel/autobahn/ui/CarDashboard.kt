// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.output.LocalCarVideoFormat
import dev.quantumbagel.autobahn.carlink.CarProfiles
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.KeepsScreenOn
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.OnDisplay
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.KeyFocusHost
import dev.quantumbagel.autobahn.render.dashboardFocus
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import kotlinx.coroutines.delay

/**
 * The car display: the same desk the phone draws, at the car's own display profile (picture size and
 * density from the negotiated video format), driven by the same Home state. Every touch on it reaches Home as an
 * [OnDisplay] intent, so it is hit-tested and planned on the car's profile. What appears over the windows (a page, a
 * question, a notice) is sized for the car ([DashSurface.CAR]) and stays beside the edge. Anything that
 * needs typing or the phone's settings says to use the phone. Composed by `:car` inside its presentation.
 *
 * Until this car may be used it isn't there ([CarLocked]), and with it no car display for the rest of the app.
 */
@Composable
fun CarDashboard(container: AppContainer) {
    val format = LocalCarVideoFormat.current
    if (format == null) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val now by container.carWhileLocked.state.collectAsState()
    if (now.open != true) return CarLocked(now)
    val name = stringResource(R.string.profile_car_screen)
    // The car said where its driver sits before it asked for a picture.
    val profile = remember(format, name) {
        CarProfiles.from(format, name, container.carSources.value.state.value.driverOnRight)
    }
    DisposableEffect(profile) {
        container.car.onCarProfile(profile)
        onDispose { container.car.onCarProfile(null) }
    }
    LaunchedEffect(Unit) { container.controller.start() }
    KeepsScreenOn(carRuns = true)
    val controller = container.controller
    val ui by controller.carState.collectAsState()
    val frame by container.vehicleFeed.frames.collectAsStateWithLifecycle()
    val carNight = frame.view.signals.reading(Signals.NIGHT).flag
    val hostDark = carNight ?: isSystemInDarkTheme()
    val theme = ui.document?.theme ?: ThemeRef()
    val palette = remember(theme.mode, hostDark) { ThemeResolver.resolve(theme, hostDark) }
    val dispatch: (HomeIntent) -> Unit = remember(profile) { { controller.onIntent(OnDisplay(profile, it)) } }
    AutobahnTheme(palette, theme) {
        KeyFocusHost(Modifier.fillMaxSize().background(palette.background.toColor())) {
            val appWindows by container.windows.mode.collectAsState()
            if (requiredWindowSetup(appWindows, ui.appWindowsOn, container.safeStart) != null) {
                Box(Modifier.fillMaxSize().padding(Dash.space6), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.windows_required_on_phone),
                        color = palette.onSurface.toColor(), style = MaterialTheme.typography.headlineSmall,
                    )
                }
                return@KeyFocusHost
            }
            val doc = ui.document ?: return@KeyFocusHost
            val solved = remember(doc, profile) { container.solver.solve(doc, profile) }
            val talkOpen by container.assistant.openOn.collectAsState()
            val talking = talkOpen == TalkSurfaceKind.CAR
            // The car display is drawn at the car's own size: the edge is exactly where `:core` solved it.
            val side = solved.rail.dock == DockPosition.START || solved.rail.dock == DockPosition.END
            val frame = workspaceFrame(container, ui, true, talking, dispatch)
            val send = frame.send
            CompositionLocalProvider(
                LocalWorkspace provides frame,
                LocalDashSurface provides DashSurface.CAR,
                LocalEdgeHost provides EdgeHost(stopSimulated = container.developer?.stopSimulated),
                LocalRailEdge provides RailEdge(
                    solved.rail.dock, (if (side) solved.rail.boundsDp.width else solved.rail.boundsDp.height).toFloat().dp,
                ),
            ) {
                DeskHost(
                    container, ui, frame, DashboardState(doc, palette, ui.appContext(onPhone = false), motionAllowed = true),
                    profile, talking, Modifier.fillMaxSize().dashboardFocus(),
                )
                HomeSheet(ui, send, onCar = true)
                TalkOverlay(container, TalkSurfaceKind.CAR)
                Box(Modifier.fillMaxSize().padding(LocalRailEdge.current.room())) {
                    if (ui.sheetFor(onCar = true) == null && !talking) WorkspaceAlerts(container, frame, ui.drive.homeRestricted)
                    val notice = ui.notice?.takeUnless { frame.workspace.center }
                    CarNotice(
                        notice?.let { noticeMessage(it) }, notice?.id, onEnd = { send(ShellIntent.DismissNotice(it)) },
                        onUndo = if (notice?.offerUndo == true) ({ send(EditIntent.Undo) }) else null,
                    )
                }
                RoadOverlay(container)
            }
        }
    }
}

/**
 * The latest notice, for a few seconds, along the top of the content (the phone may be in a pocket): one short line
 * in the inverse tone, so it reads over any window. One with [onUndo] has its Undo beside it and stays longer. [onEnd] gets the one that had its time, so that it does not come back when a
 * panel over it closes.
 */
@Composable
private fun CarNotice(
    message: String?, id: Long?, onEnd: (Long) -> Unit, onUndo: (() -> Unit)?,
) {
    var shown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        shown = message
        if (message != null) {
            delay(if (onUndo != null) CAR_UNDO_MILLIS else CAR_NOTICE_MILLIS)
            shown = null
            if (id != null) onEnd(id)
        }
    }
    val text = shown ?: return
    val palette = LocalPalette.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier
                .padding(Dash.space3)
                .widthIn(max = 720.dp)
                .clip(Dash.control)
                .background(palette.onSurface.toColor()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.titleLarge,
                color = palette.surface.toColor(),
                maxLines = 1 + labelLines(),
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = Dash.space6, vertical = Dash.space4),
            )
            if (onUndo != null) {
                Box(
                    Modifier
                        .heightIn(min = Dash.CAR_TARGET)
                        .widthIn(min = Dash.CAR_TARGET)
                        .clickable(role = Role.Button) {
                            shown = null
                            onUndo()
                            if (id != null) onEnd(id)
                        }
                        .padding(horizontal = Dash.space6),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.action_undo), style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, color = palette.surface.toColor(),
                    )
                }
            }
        }
    }
}

private const val CAR_NOTICE_MILLIS = 5_000L

/** As long as a notice with Undo stays on the phone. */
private const val CAR_UNDO_MILLIS = 10_000L
