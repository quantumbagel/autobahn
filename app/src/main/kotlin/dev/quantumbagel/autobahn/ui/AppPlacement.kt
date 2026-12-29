// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.PaneSlot
import dev.quantumbagel.autobahn.core.geometry.RectPx
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.Shortcut
import dev.quantumbagel.autobahn.display.AppOpenMode
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.render.outOfReach

import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.ModeState
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun LaunchableApp.placeIn(pane: PaneId) =
    EditIntent.ChooseContent(pane, PaneContent.App(packageName, HostingMode.EMBEDDED, label))

/** Only use physical targets when the dashboard is actually drawing this device's unscaled layout. */
internal fun HomeUiState.canPlaceLive(shown: DisplayProfile, device: DisplayProfile, placement: SheetPlacement): Boolean =
    placement == SheetPlacement.TABLET_APPS && shown == device && profile == device &&
        !sheetOnCar && carKey == null && appsElsewhere != null && !appsOnCar &&
        document != null && document.fullscreen == null && !editing && displayProblems.isEmpty() &&
        !drive.homeRestricted && !drive.restricted && appInteraction && appWindowsOn

private fun toolbarHeight(text: Float) = 88f + 48f * (text - 1f).coerceAtLeast(0f)

/** A stale rail inset or a toolbar obscuring a small first row makes direct placement misleading. */
internal fun SolvedLayout.fitsPlacement(edge: RailEdge, fontScale: Float): Boolean {
    val text = fontScale.coerceAtLeast(1f)
    val vertical = rail.dock == DockPosition.START || rail.dock == DockPosition.END
    val thickness = if (vertical) rail.boundsDp.width else rail.boundsDp.height
    if (rail.dock != edge.dock || abs(edge.thickness.value - thickness) * profile.density > 1.0) return false
    if (contentDp.width < 432 * text || panes.isEmpty()) return false
    val toolbarBottom = toolbarHeight(text) + if (rail.dock == DockPosition.TOP) thickness else 0.0
    return panes.all {
        val rect = it.boundsDp
        rect.width >= 144 * text && rect.bottom - maxOf(rect.y, toolbarBottom) >= 40 + 48 * text
    }
}

/** Tap and drag use the same cells, not the possibly inset app surfaces. The strip beside a rail isn't a pin target. */
internal class AppTargets(val app: LaunchableApp, document: ScreenDocument, layout: SolvedLayout) {
    private val existing = document.layout.panes.any { (it.content as? PaneContent.App)?.packageName == app.packageName }
    val panes: List<PaneSlot> = if (existing) emptyList() else layout.panes
    private val pinned = document.rail.shortcuts.any { it.packageName == app.packageName }
    val railFull: Boolean = !pinned && document.rail.shortcuts.size >= layout.rail.pinLimit
    val pin: RectPx? = layout.rail.boundsPx.takeIf { !pinned && !railFull }

    fun drop(x: Int, y: Int): EditIntent? {
        if (pin?.contains(x, y) == true) return EditIntent.Pin(app.packageName, app.label)
        return panes.firstOrNull { it.boundsPx.contains(x, y) }?.let { app.placeIn(it.id) }
    }
}

/** Whether the rail takes one more pin, and shows it. */
internal enum class PinRoom { FREE, HIDDEN, FULL }

/** As `FitValidator` decides it: one pin may be saved without a place on a short rail, a second one is refused. */
internal fun pinRoom(document: ScreenDocument, solver: LayoutSolver, profile: DisplayProfile): PinRoom {
    val pins = document.rail.shortcuts + Shortcut("one.more")
    val rail = solver.solve(document.copy(rail = document.rail.copy(shortcuts = pins)), profile).rail
    val hidden = pins.size - rail.items.count { it.item is RailItem.App }
    return when {
        pins.size > rail.pinLimit || hidden > 1 -> PinRoom.FULL
        hidden == 1 -> PinRoom.HIDDEN
        else -> PinRoom.FREE
    }
}

internal enum class AppChoice { RESTORE, SHOW, PLACE, TEMPORARY, FULL, FULL_NO_RAIL }

/**
 * The ways to open one app that do something now. [here]: this display runs the apps. [behind]: its window is under
 * something else, so there is a reason to ask for it. A minimized window can only come back first.
 */
internal fun appChoices(
    windowsOn: Boolean, here: Boolean, hasWindow: Boolean, minimized: Boolean, behind: Boolean,
): List<AppChoice> = when {
    !windowsOn -> emptyList()
    minimized -> listOf(AppChoice.RESTORE)
    else -> buildList {
        if (!hasWindow) add(AppChoice.PLACE) else if (here && behind) add(AppChoice.SHOW)
        if (here) {
            if (!hasWindow) add(AppChoice.TEMPORARY)
            add(AppChoice.FULL)
            add(AppChoice.FULL_NO_RAIL)
        }
    }
}

/** Everything that can be done with one app. A hold is a shortcut to it; Apps, Recent apps and placement have a button. */
@Composable
internal fun AppOptions(
    app: LaunchableApp, ui: HomeUiState, env: SheetEnvironment, windows: ModeState, onIntent: (HomeIntent) -> Unit,
    close: () -> Unit, up: (() -> Unit)?,
) {
    val frame = LocalWorkspace.current ?: return
    val workspace = frame.workspace
    val doc = ui.document
    val pane = workspace.window(app.packageName)
    val choices = appChoices(
        windows is ModeState.On, frame.tasksEnabled, hasWindow = pane != null,
        minimized = doc?.layout?.isMinimized(pane) == true,
        behind = frame.overlay || (doc?.fullscreen != null && doc.fullscreen != pane),
    )
    fun open(mode: AppOpenMode) = workspace.show(app.packageName, app.label, mode, frame.dispatch)
    SheetFrame(app.label, close, onBack = up) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
            choices.forEach { choice ->
                when (choice) {
                    AppChoice.RESTORE, AppChoice.SHOW, AppChoice.PLACE -> ListRow(
                        stringResource(
                            when (choice) {
                                AppChoice.RESTORE -> R.string.app_restore_window
                                AppChoice.SHOW -> R.string.app_show_window
                                else -> R.string.workspace_dashboard
                            },
                        ),
                        icon = R.drawable.ic_layout, onClick = { open(AppOpenMode.DASHBOARD) },
                    )
                    AppChoice.TEMPORARY -> ListRow(
                        stringResource(R.string.workspace_temporary), detail = stringResource(R.string.place_temporary_detail),
                        icon = R.drawable.ic_screens, onClick = { open(AppOpenMode.TEMPORARY) },
                    )
                    AppChoice.FULL -> ListRow(
                        stringResource(R.string.pane_fullscreen), detail = stringResource(R.string.app_full_detail),
                        icon = R.drawable.ic_fullscreen, onClick = { open(AppOpenMode.EXPANDED) },
                    )
                    AppChoice.FULL_NO_RAIL -> ListRow(
                        stringResource(R.string.app_full_no_rail), detail = stringResource(R.string.app_full_no_rail_detail),
                        icon = R.drawable.ic_window, onClick = { open(AppOpenMode.IMMERSIVE) },
                    )
                }
            }
            if (windows is ModeState.On && !workspace.car && ui.appsOnCar) {
                Body(stringResource(R.string.app_runs_on_car), muted = true)
            }
            val pin = doc?.rail?.shortcuts?.firstOrNull { it.packageName == app.packageName }
            val room = remember(doc, env) { doc?.let { pinRoom(it, env.solver, env.profile) } ?: PinRoom.FREE }
            if (!ui.drive.homeRestricted) ListRow(
                if (pin == null) stringResource(R.string.rail_pin_app) else stringResource(R.string.rail_unpin, app.label),
                detail = when {
                    pin != null || room == PinRoom.FREE -> null
                    room == PinRoom.FULL -> stringResource(R.string.app_pin_full)
                    else -> stringResource(R.string.app_pin_hidden)
                },
                icon = R.drawable.ic_pin, enabled = pin != null || room != PinRoom.FULL,
                onClick = {
                    close()
                    onIntent(if (pin == null) EditIntent.Pin(app.packageName, app.label) else EditIntent.Unpin(RailItem.App(pin).id))
                },
            )
            ListRow(
                stringResource(if (workspace.car) R.string.workspace_phone else R.string.workspace_external),
                icon = R.drawable.ic_phone,
                onClick = { close(); onIntent(ShellIntent.LaunchOnPhone(app.packageName, app.label)) },
            )
        }
    }
}

@Composable
internal fun AppPlacementHost(
    ui: HomeUiState, env: SheetEnvironment, request: Sheet.PlaceApp?, placement: SheetPlacement, appsOn: Boolean,
    onIntent: (HomeIntent) -> Unit, launcher: @Composable (SheetPlacement, LauncherDrag?) -> Unit,
) {
    val frame = LocalWorkspace.current
    val rail = LocalRailEdge.current
    val exit = LocalSheetExit.current
    val send by rememberUpdatedState(onIntent)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // This Box shares HomeScreen's safe-area origin, unlike window or screen coordinates.
        val device = DisplayProfile(
            stringResource(R.string.profile_this_device), constraints.maxWidth.coerceAtLeast(1),
            constraints.maxHeight.coerceAtLeast(1), (LocalDensity.current.density * 160).roundToInt(),
        )
        val doc = ui.document
        val ready = appsOn && frame?.tasksEnabled == true && !ui.drive.homeRestricted
        val live = if (doc != null && ready && !frame.overlay && !frame.hideRail &&
            ui.canPlaceLive(env.profile, device, placement)
        ) {
            val text = LocalDensity.current.fontScale
            remember(doc, env.solver, device) { env.solver.solve(doc, device) }.takeIf { it.fitsPlacement(rail, text) }
        } else null

        if (request == null) {
            val drag = if (live == null || doc == null || frame == null) null else remember(doc, live, frame.workspace) {
                val workspace = frame.workspace
                LauncherDrag(doc, live) { edit ->
                    // The controller may have advanced before the new layout reached composition.
                    val now = workspace.ui.value
                    if (now.sheet == Sheet.HomeMenu && now.document == doc &&
                        now.canPlaceLive(env.profile, device, placement) && workspace.canSwitch()
                    ) {
                        exit?.comeBack()
                        send(edit)
                    }
                }
            }
            val held = drag?.held
            SideEffect { exit?.hidden = held != null }
            val waiting = exit?.waiting == true
            val away = held != null || waiting
            // Keep the grid in the pointer path until release. Removing it would cancel the drag.
            Box(
                Modifier.fillMaxSize().onGloballyPositioned { drag?.host = it }
                    .graphicsLayer { alpha = if (away) 0f else 1f }
                    .then(if (away) Modifier.clearAndSetSemantics { } else Modifier)
                    .then(if (waiting) Modifier.outOfReach() else Modifier),
            ) { launcher(placement, drag) }
            // The launcher is still there, but nobody can see what a tap would press.
            if (waiting) Box(Modifier.fillMaxSize().padding(rail.room()).pointerInput(Unit) {})
            if (held != null) PlacementOverlay(held, ui, env, onIntent, drag = drag)
        } else {
            val app = LaunchableApp(request.packageName, request.label)
            val temporary: (() -> Unit)? = if (ready && frame.workspace.window(app.packageName) == null) {
                { frame.workspace.show(app.packageName, app.label, AppOpenMode.TEMPORARY, frame.dispatch) }
            } else null
            // Placement steps out before the options come in, so Back from them never leads round in a circle.
            val more: (() -> Unit)? = if (ui.sheetParents.lastOrNull() is Sheet.WindowOptions) null else ({
                onIntent(ShellIntent.Back)
                onIntent(ShellIntent.OpenSheet(Sheet.WindowOptions(app)))
            })
            val targets = if (live != null && doc != null) AppTargets(app, doc, live) else null
            if (targets != null && targets.panes.isNotEmpty() && temporary != null) {
                PlacementOverlay(targets, ui, env, onIntent, temporary = temporary, more = more)
            } else {
                MapPlacement(ui, app, env, temporary, more, onIntent)
            }
        }
    }
}

@Composable
private fun MapPlacement(
    ui: HomeUiState, app: LaunchableApp, env: SheetEnvironment, temporary: (() -> Unit)?, more: (() -> Unit)?,
    onIntent: (HomeIntent) -> Unit,
) {
    SheetFrame(
        stringResource(R.string.place_app_title, app.label), { onIntent(ShellIntent.CloseSheet) },
        onBack = if (ui.sheetParents.isEmpty()) null else ({ onIntent(ShellIntent.Back) }),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            if (ui.drive.homeRestricted) {
                Body(ui.drive.summary, muted = true)
                return@Column
            }
            if (temporary != null) ListRow(
                stringResource(R.string.workspace_temporary), detail = stringResource(R.string.place_temporary_detail),
                icon = R.drawable.ic_screens, onClick = temporary,
            )
            Body(stringResource(R.string.place_app_detail), muted = true)
            ui.document?.let { doc ->
                LayoutMap(doc, env, app, windowNames(ui, env)) { pane -> onIntent(app.placeIn(pane)) }
            }
            if (more != null) ListRow(stringResource(R.string.app_more_ways), icon = R.drawable.ic_more, onClick = more)
        }
    }
}

/** Use the solver's rounded edges and physical left, including on a right-to-left device. */
@Composable
private fun Modifier.cell(rect: RectPx, origin: IntOffset = IntOffset.Zero): Modifier {
    val density = LocalDensity.current
    return absoluteOffset { IntOffset(rect.left, rect.top) - origin }
        .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PlacementOverlay(
    targets: AppTargets, ui: HomeUiState, env: SheetEnvironment, onIntent: (HomeIntent) -> Unit,
    temporary: (() -> Unit)? = null, more: (() -> Unit)? = null, drag: LauncherDrag? = null,
) {
    val palette = LocalPalette.current
    val rail = LocalRailEdge.current
    val title = stringResource(R.string.place_app_title, targets.app.label)
    // Window identity survives docking and swapping, even if the visual order is reversed.
    val names = windowNames(ui, env)
    val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val toolbarBottom = toolbarHeight(text).dp + if (rail.dock == DockPosition.TOP) rail.thickness else 0.dp
    val hover = drag?.hover
    val focus = if (drag == null) {
        val motion = rememberSheetMotion(SheetPlacement.TASK, still = true)
        RecoverFocus(motion.focus, motion, lost = motion.takesFocus)
        FocusSurface(motion.focus)
        Modifier.focusRequester(motion.focus).onFocusChanged { motion.hasFocus = it.hasFocus }.focusGroup()
            .semantics { paneTitle = title; isTraversalGroup = true; testTagsAsResourceId = true }
            .testTag(SheetPlacement.TASK.tag)
    } else Modifier.clearAndSetSemantics { }
    // A full-window paneTitle occludes the rail for accessibility even though touch can reach it. In tap
    // mode, inset the semantics group and translate solver coordinates once. Drag also targets the rail.
    val inset = if (drag == null) Modifier.padding(rail.room()) else Modifier
    val thickness = with(LocalDensity.current) { rail.thickness.roundToPx() }
    val origin = when (rail.dock.takeIf { drag == null }) {
        DockPosition.START -> IntOffset(thickness, 0)
        DockPosition.TOP -> IntOffset(0, thickness)
        else -> IntOffset.Zero
    }
    Box(Modifier.fillMaxSize().then(inset).then(focus), contentAlignment = AbsoluteAlignment.TopLeft) {
        val dim = if (drag == null) Modifier else Modifier.padding(rail.room())
        Box(Modifier.fillMaxSize().then(dim).background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA)).pointerInput(Unit) {})
        targets.panes.forEach { slot ->
            val action = targets.app.placeIn(slot.id)
            val active = hover == action
            val empty = slot.content == PaneContent.Empty
            val name = names[slot.id] ?: paneLabel(slot.content, env)
            val label = if (empty) stringResource(R.string.place_here) else stringResource(R.string.place_replace, name)
            val description = stringResource(
                if (empty) R.string.place_in_window else R.string.place_replace_with, targets.app.label, name,
            )
            val shape = RoundedCornerShape(Dash.windowCorner)
            val tap = if (drag != null) Modifier else Modifier.clickable(role = Role.Button) { onIntent(action) }
                .semantics(mergeDescendants = true) { contentDescription = description }
            Box(
                Modifier.cell(slot.boundsPx, origin).clip(shape)
                    // Replace the empty pane's own invitation, rather than painting two prompts on top of each other.
                    .then(
                        if (empty) Modifier.background(palette.surface.toColor())
                            .background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA)) else Modifier,
                    )
                    .background(if (active) palette.accent.toColor().copy(alpha = 0.24f) else Color.Transparent)
                    .border(if (active) 4.dp else 2.dp, if (active) palette.accent.toColor() else Color.White.copy(alpha = 0.56f), shape)
                    .then(tap)
                    .padding(top = (toolbarBottom - slot.boundsDp.y.toFloat().dp).coerceAtLeast(0.dp))
                    .padding(Dash.space2),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, Modifier.clip(Dash.control)
                        .background(if (active) palette.accent.toColor() else palette.surface.toColor())
                        .padding(horizontal = Dash.space4, vertical = Dash.space3),
                    color = if (active) palette.onAccent.toColor() else palette.onSurface.toColor(),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (drag != null) {
            targets.pin?.let { bounds ->
                Box(Modifier.cell(bounds).border(if (hover is EditIntent.Pin) 6.dp else 2.dp, palette.accent.toColor()))
            }
            DragBadge(drag, targets, env.images)
        } else if (temporary != null) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(Dash.space3), contentAlignment = Alignment.TopCenter) {
                // On a narrow tablet the app's name needs the room; Apps has the same options.
                val options = more?.takeIf { maxWidth >= 560.dp * text }
                Row(
                    Modifier.widthIn(max = 600.dp * text).fillMaxWidth().clip(Dash.panel).background(palette.surface.toColor())
                        .pointerInput(Unit) {}.padding(Dash.space1),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space2),
                ) {
                    IconAction(R.drawable.ic_back, stringResource(R.string.action_back)) { onIntent(ShellIntent.Back) }
                    Text(
                        title, Modifier.weight(1f), color = palette.onSurface.toColor(), style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    SecondaryButton(stringResource(R.string.workspace_temporary), temporary, icon = R.drawable.ic_screens)
                    if (options != null) IconAction(
                        R.drawable.ic_more, stringResource(R.string.app_more_ways), onClick = options,
                    )
                    IconAction(R.drawable.ic_close, stringResource(R.string.action_close)) { onIntent(ShellIntent.CloseSheet) }
                }
            }
        }
    }
}
