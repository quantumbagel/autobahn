// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.clock.ClockReading
import dev.quantumbagel.autobahn.core.edit.DividerSpans
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DividerRef
import dev.quantumbagel.autobahn.core.geometry.FitValidator
import dev.quantumbagel.autobahn.core.geometry.LayoutSolver
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.DpSize
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.home.RailAppState
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPaneContext
import dev.quantumbagel.autobahn.panes.AppPanePresenter
import dev.quantumbagel.autobahn.panes.AppPaneRender
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.TextScaling
import dev.quantumbagel.autobahn.theme.androidFontScale
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.ExplainedPane
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.tiles.TileRenderers
import dev.quantumbagel.autobahn.ui.LocalWorkspace
import dev.quantumbagel.autobahn.ui.RailStatusButton
import dev.quantumbagel.autobahn.ui.RecoverFocus
import dev.quantumbagel.autobahn.ui.animationsOn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** Microphone status shown inside Home. */
enum class RailTalk {
    IDLE,

    /** The microphone is open. */
    LISTENING,

    /** The assistant is working or speaking. */
    BUSY,
}

/** What the rail shows besides its items: whether Back does anything, whether Home's panel is open, the apps. */
@Immutable
data class RailStatus(
    val canGoBack: Boolean = false,
    val homeOpen: Boolean = false,
    /** Pinned apps by package that are in a window, or in front. */
    val apps: Map<String, RailAppState> = emptyMap(),
    /** Pinned apps that are no longer installed. */
    val unavailable: Set<String> = emptySet(),
    /** Talk can still cover this surface while its microphone and assistant are idle. */
    val talkOpen: Boolean = false,
)

/** The room the edit bar takes along the top or bottom of the content while editing, so window controls avoid it. */
@Immutable
data class EditBarInset(val atTop: Boolean, val heightDp: Float)

/** What the dashboard renderer needs about the moment, all immutable. Any host builds one. */
@Immutable
data class DashboardState(
    val document: ScreenDocument,
    val palette: Palette,
    val editing: Boolean = false,
    val swapSource: PaneId? = null,
    /** App panes: their runtime slots, the mode, the driving gate, and whether this host runs them live. */
    val apps: AppPaneContext = AppPaneContext(),
    val rail: RailStatus = RailStatus(),
    /** Only while the host draws an edit bar over the content; tools in the rail ([railToolArea]) need none. */
    val editBar: EditBarInset? = null,
    /**
     * The dividers can be moved on the dashboard itself, outside edit mode. The host says so only while the layout fits
     * this display and nobody is editing on another display. Turning false discards a drag at once.
     */
    val resizable: Boolean = false,
    /**
     * Windows may be drawn moving to a new place. The live dashboards say so; previews do not. Turning false ends a movement in the same frame, and
     * the change that comes with it, or with turning true, is simply there. Android's own animation switch counts too.
     */
    val motionAllowed: Boolean = false,
    /** Names the display that is edited here when it is another one than this. */
    val editingFor: String? = null,
)

/** Something lies over the windows: a sheet, Talk, or what the host says ([overlaid]). They take no input under it. */
internal fun DashboardState.covered(overlaid: Boolean): Boolean = overlaid || rail.homeOpen || rail.talkOpen

/** Windows and dividers can be dragged, stepped and chosen from here. */
internal fun DashboardState.arrangeable(overlaid: Boolean): Boolean =
    swapSource == null && !covered(overlaid) && (editing || resizable)

/**
 * The windows' own controls can be reached with the keyboard: not under the editor, a sheet or another panel with a scrim
 * ([panelOver]). Talk has none and leaves them in use.
 */
internal fun DashboardState.reachable(panelOver: Boolean): Boolean = !editing && !rail.homeOpen && !panelOver

/**
 * How an app pane is drawn when it runs ([AppPaneShow.LIVE]) or shows `:windows`' "App windows is off" placeholder
 * ([AppPaneShow.OFF]). The app passes `:windows`' `AppPane`; [STATIC] (tests, hosts without App windows) explains.
 */
interface AppPaneRenderer {
    @Composable
    fun Content(render: AppPaneRender, pane: PaneModel, profile: DisplayProfile, send: (SurfaceIntent) -> Unit)

    companion object {
        val STATIC: AppPaneRenderer = object : AppPaneRenderer {
            @Composable
            override fun Content(
                render: AppPaneRender,
                pane: PaneModel,
                profile: DisplayProfile,
                send: (SurfaceIntent) -> Unit
            ) {
                ExplainedPane(render.label, stringResource(R.string.app_pane_preview), R.drawable.ic_window)
            }
        }
    }
}

/** The long-lived parts the renderer uses: `:core`'s solver (through the mapper), the tile and app pane renderers. */
class DashboardEnvironment(
    val mapper: RenderModelMapper,
    val tiles: TileRenderers,
    val appPanes: AppPaneRenderer = AppPaneRenderer.STATIC,
    /** A picked wallpaper and pinned apps' icons, loaded on demand. */
    val images: DashboardImages = DashboardImages.NONE,
    /** The time for the head of the rail; null draws none (a preview, a test). */
    val clock: StateFlow<ClockReading>? = null,
    /** What the microphone is doing, read where Home is drawn. */
    val railTalk: @Composable () -> RailTalk = { RailTalk.IDLE },
    /** How far each divider can go, with the editor's own registry and compat profiles. Null: no divider can be moved. */
    val dividers: DividerSpans? = null,
    /** The editor's fit check, so a drag shows the docking that will be used and says when there is no room. */
    val fit: FitValidator? = null,
    /** The rules for windows, with the editor's own solver and minimums. */
    val plans: DeskPlans = DeskPlans(LayoutSolver(), null),
    /** The least room a tile can be read in at text size 1, by its id. */
    val tileRoom: (String) -> DpSize? = { null },
)

/** Controllers only for this picture, not the other display showing the same pane id. */
internal val LocalResizeViews = staticCompositionLocalOf<MutableMap<PaneId, AppPaneController>?> { null }

/**
 * The one dashboard renderer: the rail and the windows of [DashboardState.document] on [profile], at the rectangles
 * `:core`'s `LayoutSolver` computed. Compose does not decide any geometry: children are placed at `RectDp.toPx` of the
 * solved rectangles. The surface keeps the profile's aspect ratio and scales to the space it is given (letterboxed),
 * so the same call draws local Home (scale 1), a car output (`Presentation` or off-screen surface sized to the car's
 * profile) and the settings preview (scaled down, [interactive] false).
 *
 * The look: the rail is an ink strip in every theme; windows are flat panels that fill their cell, separated by the
 * solver's 8 dp gap, with one corner radius. A running app and one of our own tiles get the same frame.
 *
 * What is selected and an unfinished drag are local. A drag transforms the existing app surfaces without resizing
 * their displays. Letting go sends one [SurfaceIntent]. Leaving edit mode, losing [DashboardState.resizable], a new
 * document, a sheet, Talk or Back discards it.
 *
 * With [DashboardState.motionAllowed] a swap, a docking, full screen and a restored window are drawn on their way
 * ([WindowMotion]): the windows are measured at their final size once, then drawn on their way there.
 *
 * Not [interactive], it is a picture: nothing in it can be pressed, focused or found by an accessibility service.
 *
 * @param railTools the edit tools, drawn in place of the pins between status and Back while [DashboardState.editing].
 *   Composed at the host's density, in a box of exactly the [RailToolArea] it is given. Not used where [railToolArea]
 *   is null; the host then draws its tools elsewhere and passes [DashboardState.editBar].
 */
@Composable
fun DashboardSurface(
    state: DashboardState,
    profile: DisplayProfile,
    environment: DashboardEnvironment,
    onIntent: (SurfaceIntent) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    railTools: (@Composable (RailToolArea) -> Unit)? = null,
) {
    val frame = LocalWorkspace.current.takeIf { interactive }
    val front = frame?.front
    val model = remember(state.document, profile, frame?.immersive, front) {
        val solved = environment.mapper.build(state.document, profile)
        when {
            front != null -> environment.mapper.switchTo(solved, front.pane, front.pkg, frame.immersive)
            frame?.immersive == true -> solved.immersiveApp()
            else -> solved
        }
    }
    // Apps that are open but not shown stay composed under their own keys. One that is switched to is in the model.
    val parked = if (!interactive) emptyList() else remember(state.document, profile, model) {
        environment.mapper.parkedApps(state.document, profile).filter { app -> model.panes.none { it.id == app.id } }
    }
    val send by rememberUpdatedState(if (interactive) onIntent else { _: SurfaceIntent -> })
    val palette = state.palette
    AutobahnTheme(palette) {
        val picture = if (interactive) Modifier else Modifier.clearAndSetSemantics { }.outOfReach()
        BoxWithConstraints(
            modifier.then(picture).background(palette.background.toColor()), contentAlignment = Alignment.Center,
        ) {
            val byWidth = maxWidth.value / model.widthDp.toFloat()
            val byHeight = if (constraints.hasBoundedHeight) maxHeight.value / model.heightDp.toFloat() else byWidth
            val scale = minOf(byWidth, byHeight).takeIf { it.isFinite() && it > 0f } ?: 1f
            val outer = LocalDensity.current
            // The document's text size times Android's, together bounded (TextScaling).
            val textScale = TextScaling.effective(state.document.theme.textScale, androidFontScale())
            val inner = remember(outer.density, scale, textScale) { Density(outer.density * scale, textScale) }
            // Keep the selection through resizes and fullscreen/restore, not across layouts or edit sessions.
            val editing = interactive && state.editing
            val padY = ((maxHeight.value / scale - model.heightDp) / 2).coerceAtLeast(0.0)
            val paneIds = if (editing) state.document.layout.panes.map { it.id }.toSet() else emptySet()
            // Held with a key on the dashboard: edit mode opens with this window chosen and its menu out.
            var menuFor by remember { mutableStateOf<PaneId?>(null) }
            var picked by remember(editing, profile, state.document.activeScreen, paneIds) {
                mutableStateOf(menuFor?.takeIf { it in paneIds })
            }
            val overlaid = front != null || frame?.overlay == true || frame?.hideRail == true
            val covered = state.covered(overlaid)
            val movable = interactive && state.arrangeable(overlaid)
            val canRestore = interactive && model.fullscreen != null && state.arrangeable(frame?.overlay == true)
            var menu by remember(picked, movable) { mutableStateOf(picked != null && picked == menuFor) }
            // Selecting with the keyboard goes on in the window's actions, which come last in the order of Tab.
            var picks by remember(editing) { mutableIntStateOf(if (picked != null) 1 else 0) }
            LaunchedEffect(menuFor, editing) {
                // Editing may be refused (the phone is arranging this car's layout): the next time is not about this window.
                if (menuFor != null && !editing) delay(MENU_WAIT_MILLIS)
                menuFor = null
            }
            val actions = remember { FocusRequester() }
            RecoverFocus(actions, picks, lost = picks > 0)
            // The Swap button goes away with the menu: the keyboard goes on at the first window to swap with.
            val swapTarget = state.swapSource?.takeIf { editing && !covered }?.let { source ->
                model.panes.firstOrNull { it.id != source && it.id !in model.hidden }?.id
            }
            val swapFocus = remember { FocusRequester() }
            RecoverFocus(swapFocus, state.swapSource, lost = swapTarget != null)
            val reachable = interactive && state.reachable(panelOver = front == null && frame?.overlay == true)
            val layout = state.document.layout
            var stepping by remember(editing, movable, profile, layout.ids, layout.minimizedPanes, state.document.activeScreen) {
                mutableStateOf<Stepping?>(null)
            }
            var discarded by remember { mutableIntStateOf(0) }
            val views = remember { mutableMapOf<PaneId, AppPaneController>() }
            val gestures = remember(editing, movable, profile, layout.ids, layout.minimizedPanes, discarded) { ArrangeGestures() }
            val pending = gestures.pending
            LaunchedEffect(gestures, pending) {
                if (pending != null) {
                    delay(SAVE_WAIT_MILLIS)
                    views.values.forEach { it.discardPreparedResize() }
                    gestures.revised(null)
                }
            }
            val still = !interactive || !state.motionAllowed || !animationsOn()
            val scene = remember(model, front) { model.scene(front?.pane) }
            val stage = remember { MotionStage() }
            val started = remember(scene) { if (pending == null) stage.next(scene, still) else null }
            val motion = started?.takeUnless { still || it.done }
            LaunchedEffect(motion) { motion?.run() }
            SideEffect {
                // What was cut short is over, also when movement is allowed again before its time is up.
                if (still) started?.finish()
                stage.drawn(scene, motion, still)
            }
            val leaving = motion?.held?.filter { it.kind !is PaneKind.App }.orEmpty()
            fun edge(pane: PaneId): CardEdge? = when {
                !editing -> null
                pane == picked -> CardEdge(palette.accent.toColor(), 3.dp)
                else -> CardEdge(palette.outline.toColor(), 1.dp)
            }

            val car = frame?.workspace?.car == true
            val target = if (car) Dash.CAR_TARGET else Dash.TARGET
            val unit = 1f / scale
            val haptics = LocalHapticFeedback.current.takeUnless { car }
            val names = if (!movable && !canRestore && state.swapSource == null) emptyMap() else {
                val kinds = layout.panes.map { it.id to RenderModelMapper.kindOf(it.content) }
                val titles = kinds.map { (_, kind) -> kindTitle(kind, environment) }
                kinds.map { it.first }.zip(numbered(titles)).toMap()
            }
            val controls = remember(gestures, model, environment.dividers, environment.mapper) {
                if (!movable || environment.dividers == null) emptyMap() else model.dividers.mapNotNull { divider ->
                    val span = environment.dividers.of(state.document, profile, divider.ref)?.takeIf { it.movable }
                        ?: return@mapNotNull null
                    divider.ref to DividerControl(span, state.document.revision, gestures) { send(it) }
                }.toMap()
            }
            val paths = remember(controls) {
                controls.mapValues { DividerProjection(it.value.span, model, environment.mapper, gestures) }
            }
            val active = gestures.active
            val preview = paths[active]
            val grip = controls[active]
            var previous by remember(gestures) { mutableStateOf(model) }
            if (previous != model) SideEffect {
                previous = model
                gestures.revised(grip?.span)
            }
            val flight = gestures.flight
            LaunchedEffect(gestures, flight, pending, still) {
                if (flight != null && pending == null && grip != null && preview != null) {
                    val speed = if (still) 0f else coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                    try {
                        grip.settle(flight, speed) { preview.prepare(views, model, speed > 0f) }
                    } finally {
                        if (gestures.pending == null) views.values.forEach { it.discardPreparedResize() }
                    }
                }
            }
            val mover = remember(gestures, model, environment, unit) {
                if (!movable || model.fullscreen != null || model.panes.size < 2) null else PaneMover(
                    model, environment.mapper, environment.fit, gestures,
                    edgeDp = minOf(EDGE_DP * unit, minOf(model.content.width, model.content.height) * 0.2),
                    liftDp = LIFT_DP * unit,
                ) { send(it) }
            }

            val selected = picked?.let(model::pane)?.takeIf { editing && movable && it.id !in model.hidden }
            val expanded = menu && selected != null
            val steps = stepping?.takeIf { it.ref in controls }

            // One step out for Back and for a tap beside them: a drag, the menu or the step buttons.
            val open = gestures.held || expanded || steps != null
            val dismiss = {
                if (gestures.held) {
                    gestures.clear()
                    discarded++
                }
                menu = false
                stepping = null
            }
            val dismissNow by rememberUpdatedState(dismiss)
            if (open && LocalOnBackPressedDispatcherOwner.current != null) BackHandler(onBack = dismiss)
            val railSend: (SurfaceIntent) -> Unit = { intent ->
                val item = (intent as? SurfaceIntent.RailTapped)?.item
                // On the dashboard Home only closes them; in edit mode it leaves edit mode, and they go with it.
                val only = open && (item == RailItem.Back || (item == RailItem.Home && !editing))
                if (open) dismiss()
                if (!only) send(intent)
            }
            val tools = if (editing && railTools != null) toolArea(model.rail.vertical, model.rail.middle, scale) else null
            Box(
                Modifier
                    .size((model.widthDp * scale).toFloat().dp, (model.heightDp * scale).toFloat().dp)
                    .clipToBounds()
                    .onEscape(open, dismiss)
                    .background(palette.background.toColor()),
            ) {
                BackdropLayer(state.document.theme.wallpaper, palette, environment.images)
                val openMenu: ((PaneId) -> Unit)? = remember(interactive, editing) {
                    if (!interactive || editing) null else { pane ->
                        menuFor = pane
                        send(SurfaceIntent.WindowMenu(pane))
                    }
                }
                CompositionLocalProvider(LocalDensity provides inner, LocalWindowMenu provides openMenu, LocalResizeViews provides views) {
                    SolvedBox(Modifier.fillMaxSize()) {
                        (parked + model.panes + leaving).forEach { pane ->
                            // Two overlapping SurfaceViews have independent hardware z-order. Park the one behind
                            // immediately rather than exposing it through the expanding window's cutout.
                            val held = pane in leaving
                            key(pane.id.value) {
                                PaneView(
                                    pane, model, state, environment, send,
                                    interactive, reachable && motion == null && preview == null,
                                    parked = pane.offscreen || pane in parked, held = held,
                                    preview = preview?.panes?.get(pane.id),
                                    motion = motion?.takeIf { it.moves(pane.id) }, edge = edge(pane.id),
                                )
                            }
                        }
                        if ((movable || canRestore) && !editing && motion == null && active == null && steps == null) {
                            HostedAppHandles(model, state.apps, names, target, unit, send, mover, haptics)
                        }
                        if (editing) {
                            val bar = state.editBar
                            val barRoom = ((bar?.heightDp ?: 0f) - padY).coerceAtLeast(0.0)
                            val visible = model.panes.filterNot { it.id in model.hidden }
                            visible.forEach { pane ->
                                key("edit", pane.id) {
                                    val inset = when (bar?.atTop) {
                                        true -> Modifier.padding(top = (barRoom - pane.bounds.y).coerceAtLeast(0.0).dp)
                                        false -> Modifier.padding(bottom = (barRoom + pane.bounds.bottom - model.heightDp).coerceAtLeast(0.0).dp)
                                        null -> Modifier
                                    }
                                    EditOverlay(
                                        pane, names[pane.id] ?: paneTitle(pane, environment), picked, state.swapSource, inset,
                                        enabled = !covered && !expanded, moving = motion?.moves(pane.id) == true,
                                        preview = preview?.panes?.get(pane.id),
                                        lifted = gestures.pane?.pane == pane.id, mover = mover, haptics = haptics,
                                        focus = swapFocus.takeIf { pane.id == swapTarget },
                                    ) {
                                        stepping = null
                                        if (state.swapSource != null) {
                                            send(SurfaceIntent.PaneTapped(pane.id, pane.bounds.width / 2, pane.bounds.height / 2))
                                        } else {
                                            // A normal PaneTapped while editing would open the picker, not select.
                                            picked = if (picked == pane.id) null else pane.id
                                            if (picked != null) picks++
                                        }
                                    }
                                }
                            }
                        }
                        gestures.pane?.takeUnless { it.refused }?.let { it.landing?.pane(it.pane) }?.let { Landing(it.bounds) }
                        if (frame != null) GuestLayer(frame, model, environment.mapper)
                        // Revealing controls overlays the existing app; never tear down or resize its surface.
                        if (frame?.hideRail != true) {
                            Box(Modifier.layoutId(model.rail.bounds).background(palette.rail.toColor()))
                            RailStatusButton(model.rail.clock, environment.clock, frame, enabled = !state.editing && !state.rail.talkOpen)
                            val homeActive =
                                state.rail.homeOpen || (frame?.foregroundPackage == null &&
                                        state.rail.apps.values.none { it == RailAppState.FRONT })
                            if (frame != null && !editing && !state.rail.homeOpen && !state.rail.talkOpen && !frame.overlay) {
                                val actions = model.rail.shortcutsRoom(target.value * unit)
                                if (frame.talkEnabled) actions.firstOrNull()?.let { bounds ->
                                    RailButton(
                                        RailItemModel(RailItem.Talk, bounds), model, homeActive, state, environment,
                                        railSend, interactive, dismissable = open,
                                    )
                                }
                                actions.getOrNull(if (frame.talkEnabled) 1 else 0)?.let { bounds ->
                                    OverviewShortcut(bounds) {
                                        if (open) dismiss()
                                        frame.send(ShellIntent.OpenSheet(Sheet.Screens))
                                    }
                                }
                            }
                            model.rail.items.filterNot { tools != null && it.item is RailItem.App }.forEach { item ->
                                key(item.id) {
                                    RailButton(item, model, homeActive, state, environment, railSend, interactive, dismissable = open)
                                }
                            }
                        }
                        // A tap beside the menu or the step buttons only closes them; the window under it never gets it.
                        if (expanded || (steps != null && !editing)) {
                            Box(Modifier.layoutId(model.content).pointerInput(Unit) { detectTapGestures { dismissNow() } })
                        }
                        // Keep misses out of the app without putting a guard above the moving grip.
                        if (active != null) Box(Modifier.layoutId(model.content).pointerInput(Unit) { detectTapGestures {} })
                        if (gestures.pane == null && motion == null) model.dividers.forEach { divider ->
                            val control = controls[divider.ref] ?: return@forEach
                            key(divider.ref) {
                                val sides = model.sides(divider.ref)
                                val size = gripDp(target, unit, editing)
                                DividerGrip(
                                    divider, divider.grip(control.span, size, if (editing) size * 2 else size),
                                    control, preview?.grips?.get(divider.ref), gestures,
                                    description = stringResource(
                                        R.string.arrange_divider,
                                        sides.first.joinToString { names[it].orEmpty() },
                                        sides.second.joinToString { names[it].orEmpty() },
                                    ),
                                    unit = unit, editing = editing, open = steps?.ref == divider.ref, haptics = haptics,
                                    onBegin = { stepping = null; menu = false },
                                    onOpen = { show ->
                                        picked = null
                                        stepping = if (!show) null else divider.bounds.let {
                                            Stepping(divider.ref, it.x + it.width / 2, it.y + it.height / 2)
                                        }
                                    },
                                )
                            }
                        }
                        if (motion != null) {
                            val whole = RectDp(0.0, 0.0, model.widthDp, model.heightDp)
                            MotionGuard(motion, if (frame?.hideRail == true) whole else model.content)
                        }
                    }
                }
                if (tools != null && railTools != null) {
                    val room = model.rail.middle
                    Box(
                        Modifier.align(AbsoluteAlignment.TopLeft)
                            .absoluteOffset((room.x * scale).toFloat().dp, (room.y * scale).toFloat().dp)
                            .size(tools.width, tools.height).clipToBounds(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CompositionLocalProvider(LocalDensity provides Density(outer.density, textScale)) { railTools(tools) }
                    }
                }
            }
            // Keep controls at host size even when a preset is letterboxed on a much smaller phone.
            val hostWidth = maxWidth.value.toDouble()
            val hostHeight = maxHeight.value.toDouble().takeIf { it.isFinite() } ?: (model.heightDp * scale)
            if (editing && !covered && !gestures.busy && !expanded && steps == null) {
                val area = arrangeArea(model, state.editBar, scale, hostWidth, hostHeight)
                // Beside the edit bar, else at the edge notices are not shown along: the top on the phone, the bottom on the car.
                val atTop = !car && state.editBar?.atTop != false
                val hint = editHint(swapping = state.swapSource != null, selected = selected != null, movable = mover != null)
                Box(
                    Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(area.x.dp, area.y.dp)
                        .size(area.width.dp, area.height.dp).padding(Dash.space2),
                    contentAlignment = if (atTop) Alignment.TopCenter else Alignment.BottomCenter,
                ) {
                    // Before the window's menu, which may lie over it.
                    EditHint(state.editingFor, hint?.let { stringResource(it, state.swapSource?.let(names::get).orEmpty()) }, Modifier)
                }
            }
            if (movable) {
                val area = arrangeArea(model, state.editBar, scale, hostWidth, hostHeight)
                fun hostX(x: Double) = (hostWidth - model.widthDp * scale) / 2 + x * scale
                fun hostY(y: Double) = (hostHeight - model.heightDp * scale) / 2 + y * scale
                fun at(r: RectDp) = Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(r.x.dp, r.y.dp).width(r.width.dp)
                fun beside(x: Double, y: Double, width: Dp, height: Dp, clear: Dp) = area.beside(
                    hostX(x), hostY(y), width.value.toDouble(), height.value.toDouble(), clear.value.toDouble(),
                )

                if (selected != null && !gestures.busy) {
                    val choices = model.choices(selected.id) { environment.tiles[it].configurable }
                    val row = editActionBounds(
                        model, selected.bounds, state.editBar, scale, maxWidth, maxHeight, count = choices.quickCount,
                    )
                    val height = if (expanded) minOf(row.height + choices.menuHeight(target).value, area.height) else row.height
                    val top = minOf(row.y, area.bottom - height).coerceAtLeast(area.y)
                    key(selected.id) {
                        WindowActions(
                            selected.id, names[selected.id].orEmpty(), model.fullscreen == selected.id,
                            only = !choices.minimize && selected.kind != PaneKind.Empty, choices, names, target,
                            expanded = expanded, onExpand = { stepping = null; menu = it }, focus = actions, send = send,
                            modifier = at(row.copy(y = top)).heightIn(max = (area.bottom - top).dp).onEscape(open, dismiss),
                        )
                    }
                }
                if (grip != null && pending == null && steps == null) {
                    val path = preview?.grips?.get(active)
                    val b = model.dividers.first { it.ref == active }.bounds
                    val r = beside(b.x + b.width / 2, b.y + b.height / 2, RATIO_WIDTH, RATIO_HEIGHT, target / 2 + Dash.space4)
                    MovingRatio(gestures, at(r).height(RATIO_HEIGHT).graphicsLayer {
                        val now = path?.invoke() ?: b
                        translationX = ((now.x - b.x) * scale * density).toFloat()
                        translationY = ((now.y - b.y) * scale * density).toFloat()
                    })
                }
                if (steps != null) {
                    val control = controls.getValue(steps.ref)
                    val move = gestures.divider ?: DividerMove(control.span, control.span.firstDp)
                    // Where the divider was when it was tapped, so a step does not move the buttons from under the finger.
                    val r = beside(steps.x, steps.y, stepsWidth(target), target, target / 2 + Dash.space2)
                    DividerSteps(move, control.span.axis, control, target, at(r).onEscape(open, dismiss))
                }
                gestures.pane?.let { drag ->
                    val r = beside(drag.x, drag.y, DROP_WIDTH, dropHeight(model.content), Dash.space8)
                    DropPreview(drag, model, names, at(r))
                }
            }
        }
    }
}

/** The divider whose step buttons are open, and the point (profile dp) they opened at. */
private suspend fun DividerProjection.prepare(
    views: Map<PaneId, AppPaneController>, model: SurfaceModel, animate: Boolean,
) = coroutineScope {
    for ((id, path) in panes) {
        val view = views[id] ?: continue
        val from = model.pane(id)?.bounds ?: continue
        val to = path?.invoke() ?: continue
        val pivot = previewCropOrigin(to, model.content, to.width / from.width < to.height / from.height)
        launch { view.prepareResize(animate, pivot?.pivotFractionX ?: 0.5f, pivot?.pivotFractionY ?: 0.5f) }
    }
}

@Composable
private fun MovingRatio(gestures: ArrangeGestures, modifier: Modifier) {
    val ratio by remember(gestures) {
        derivedStateOf { gestures.divider?.let { Triple(it.percent, it.span.axis, it.atMin || it.atMax) } }
    }
    val (percent, axis, limit) = ratio ?: return
    DividerRatio(percent, axis, limit, modifier)
}

private data class Stepping(val ref: DividerRef, val x: Double, val y: Double)

/** The `layoutId` of a window that is composed but not shown: measured as at [rect], placed far outside the clip. */
private data class Parked(val rect: RectDp)

/**
 * Places each child whose `layoutId` is a [RectDp] at exactly `rect.toPx(density)`, `:core`'s own rounding, so
 * neighbours share pixel edges and match the car's hit-testing. Children without one fill the box. A [Parked] child is
 * measured from the same edges, so it has the very pixels it had on screen and a hosted app is not resized.
 */
@Composable
private fun SolvedBox(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val d = density.toDouble()
        val placed = measurables.map { m ->
            val parked = m.layoutId as? Parked
            val rect = parked?.rect ?: m.layoutId as? RectDp
            if (rect == null) {
                m.measure(Constraints.fixed(constraints.maxWidth, constraints.maxHeight)) to IntOffset.Zero
            } else {
                val px = rect.toPx(d)
                val top = if (parked == null) px.top else px.top - 2 * constraints.maxHeight
                m.measure(Constraints.fixed(maxOf(0, px.width), maxOf(0, px.height))) to IntOffset(px.left, top)
            }
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placed.forEach { (placeable, at) -> placeable.place(at) }
        }
    }
}

/** Tap and long-press with an immediate pressed state (visible within a frame of touching down). */
internal fun Modifier.pressable(
    key: Any,
    interaction: MutableInteractionSource,
    onTap: (Offset) -> Unit,
    onLongPress: (() -> Unit)? = null,
): Modifier = pointerInput(key, onLongPress != null) {
    detectTapGestures(
        onPress = { offset ->
            val press = PressInteraction.Press(offset)
            interaction.emit(press)
            val released = tryAwaitRelease()
            interaction.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
        },
        onLongPress = onLongPress?.let { action -> { _: Offset -> action() } },
        onTap = { onTap(it) },
    )
}


/** The outside edge stays clear of the windows, whichever side the rail is docked on. */
@Composable
internal fun BoxScope.RailIndex(rail: RailModel, primary: Boolean, minimized: Boolean = false) {
    val edge = when (rail.dock) {
        DockPosition.START -> AbsoluteAlignment.CenterLeft
        DockPosition.END -> AbsoluteAlignment.CenterRight
        DockPosition.TOP -> Alignment.TopCenter
        DockPosition.BOTTOM -> Alignment.BottomCenter
    }
    val length = if (primary) 0.64f else 0.24f
    val mark = if (rail.vertical) Modifier.fillMaxHeight(length).width(Dash.space1)
    else Modifier.fillMaxWidth(length).height(Dash.space1)
    // Open but not on screen: the same place, without the accent that marks what is.
    val color = LocalPalette.current.let { if (minimized) it.onRail.toColor().copy(alpha = 0.6f) else it.accent.toColor() }
    Box(mark.align(edge).clip(CircleShape).background(color))
}

/** Use spare space before Back only. Never displace a saved pin or move Home as shortcuts change. */
internal fun RailModel.shortcutsRoom(minimum: Float): List<RectDp> {
    val back = items.first { it.item == RailItem.Back }.bounds
    val length = if (vertical) back.height else back.width
    if (minOf(back.width, back.height) < minimum) return emptyList()
    val end = items.filter { it.item is RailItem.App }.maxOfOrNull {
        if (vertical) it.bounds.bottom else it.bounds.right
    } ?: if (vertical) clock.bottom else clock.right
    return (1..2).map { i ->
        if (vertical) back.copy(y = back.y - i * length) else back.copy(x = back.x - i * length)
    }.takeWhile { (if (vertical) it.y else it.x) >= end - 0.01 }
}

@Composable
private fun OverviewShortcut(bounds: RectDp, open: () -> Unit) {
    val palette = LocalPalette.current
    val label = stringResource(R.string.launcher_overview)
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.layoutId(bounds).semantics { contentDescription = label }
            .combinedClickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = open),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_screens), contentDescription = null, tint = palette.onRail.toColor(),
            modifier = Modifier.size(56.dp).clip(Dash.control).focusRing(interaction, palette.onRail.toColor(), Dash.control)
                .indication(interaction, ripple(color = palette.onRail.toColor())).padding(12.dp),
        )
    }
}

@Composable
private fun RailButton(
    item: RailItemModel,
    model: SurfaceModel,
    homeActive: Boolean,
    state: DashboardState,
    environment: DashboardEnvironment,
    send: (SurfaceIntent) -> Unit,
    interactive: Boolean,
    dismissable: Boolean,
) {
    val palette = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val iconScale = state.document.theme.iconScale.toFloat()
    val app = item.item as? RailItem.App
    val label = when (item.item) {
        RailItem.Home -> stringResource(R.string.rail_home)
        RailItem.Back -> stringResource(R.string.action_back)
        RailItem.Talk -> stringResource(R.string.rail_talk)
        is RailItem.App -> RenderModelMapper.railLabel(item.item)
    }
    val frame = LocalWorkspace.current
    val front = frame?.foregroundPackage
    val appState = when {
        app == null -> RailAppState.IDLE
        front == null -> state.rail.apps[app.shortcut.packageName] ?: RailAppState.IDLE
        front == app.shortcut.packageName -> RailAppState.FRONT
        // Another app is in front of the whole layout, so a full screen window is not.
        else -> when (val own = state.rail.apps[app.shortcut.packageName]) {
            null -> RailAppState.IDLE
            RailAppState.FRONT -> RailAppState.IN_WINDOW
            else -> own
        }
    }
    val minimized = appState == RailAppState.MINIMIZED
    val unavailable = app != null && app.shortcut.packageName in state.rail.unavailable
    val home = item.item == RailItem.Home
    val talk = if (home) environment.railTalk() else RailTalk.IDLE
    val face = model.railHome(state.rail, state.editing, frame?.overlay == true, talk)
    val unpinning = state.editing && app != null
    val description = if (unpinning) stringResource(R.string.rail_unpin, label) else label
    val holdLabel = when {
        home && frame?.talkEnabled == true -> stringResource(R.string.rail_home_talk)
        frame != null && app != null && !state.editing && !unavailable -> stringResource(R.string.app_options)
        else -> null
    }
    val backEnabled = state.rail.canGoBack || state.rail.talkOpen || frame?.overlay == true || dismissable
    val active = when (item.item) {
        RailItem.Home -> homeActive
        is RailItem.App -> appState == RailAppState.FRONT && !state.rail.homeOpen
        else -> false
    }
    val dim = (item.item == RailItem.Back && !backEnabled) || unavailable
    val stateText = when {
        talk == RailTalk.LISTENING -> stringResource(R.string.rail_state_listening)
        talk == RailTalk.BUSY -> stringResource(R.string.rail_home_busy)
        appState == RailAppState.FRONT -> stringResource(R.string.rail_state_front)
        appState == RailAppState.IN_WINDOW -> stringResource(R.string.rail_state_in_window)
        minimized -> stringResource(R.string.arrange_state_minimized)
        unavailable -> stringResource(R.string.rail_state_unavailable)
        else -> null
    }
    Box(
        Modifier
            .layoutId(item.bounds)
            .then(LocalKeyFocus.current?.takeIf { home }?.let { Modifier.focusRequester(it.home) } ?: Modifier)
            // One recognizer owns release, cancellation, keyboard and accessibility actions. Keep Android's
            // long-press delay (~400 ms by default) and any longer touch-and-hold accessibility preference.
            .combinedClickable(
                interactionSource = interaction, indication = null, role = Role.Button,
                enabled = interactive && (item.item != RailItem.Back || backEnabled),
                onClickLabel = if (home) stringResource(face.action) else null,
                onClick = { send(SurfaceIntent.RailTapped(item.item)) },
                onLongClickLabel = holdLabel,
                onLongClick = if (holdLabel == null) null else ({ send(SurfaceIntent.RailLongPressed(item.item)) }),
                hapticFeedbackEnabled = true,
            )
            .semantics {
                contentDescription = description
                selected = active
                if (stateText != null) stateDescription = stateText
            },
        contentAlignment = Alignment.Center,
    ) {
        // The pressed and selected shape: a rounded tile inside the slot, so neighbours never touch.
        val w = (item.bounds.width - 24.0).coerceIn(40.0, 88.0).toFloat().dp
        val h = (item.bounds.height - 12.0).coerceIn(40.0, 68.0).toFloat().dp
        Box(
            Modifier
                .size(w, h)
                .clip(Dash.control)
                .background(if (active) palette.onRail.toColor().copy(alpha = 0.14f) else Color.Transparent)
                .focusRing(interaction, palette.onRail.toColor(), Dash.control)
                .indication(interaction, ripple(color = palette.onRail.toColor()))
                .then(if (home && holdLabel != null) holdFeedback(interaction, palette.accent.toColor()) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            val glyph = (32f * iconScale).dp
            when (item.item) {
                RailItem.Home -> HomeMark(face, talk, model.rail.vertical, glyph, palette)
                RailItem.Back -> RailIcon(
                    R.drawable.ic_back, glyph, palette.onRail.toColor().copy(alpha = if (dim) 0.32f else 1f),
                )

                RailItem.Talk -> RailIcon(R.drawable.ic_talk, glyph, palette.onRail.toColor())
                is RailItem.App -> Box(Modifier.alpha(if (dim) 0.4f else if (minimized) 0.65f else 1f)) {
                    AppMark(item.item.shortcut.packageName, label, (44f * iconScale).dp, palette, environment.images)
                }
            }
        }
        if (!unpinning && (active || appState != RailAppState.IDLE)) RailIndex(model.rail, primary = active, minimized)
        if (unpinning) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).clip(CircleShape)
                    .background(palette.onRail.toColor()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_close), contentDescription = null,
                    tint = palette.rail.toColor(), modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** Visual feedback only; combinedClickable owns the timeout and cancellation. */
@Composable
private fun holdFeedback(source: MutableInteractionSource, color: Color): Modifier {
    val pressed by source.collectIsPressedAsState()
    if (!pressed) return Modifier
    val duration = LocalViewConfiguration.current.longPressTimeoutMillis.toInt()
    val progress = remember { Animatable(0f) }
    LaunchedEffect(duration) { progress.animateTo(1f, tween(duration, easing = LinearEasing)) }
    return Modifier.drawWithContent {
        drawContent()
        val half = size.width * 0.36f * progress.value
        val y = size.height - 3.dp.toPx()
        drawLine(color, Offset(center.x - half, y), Offset(center.x + half, y), 3.dp.toPx())
    }
}

@Composable
private fun RailIcon(@DrawableRes icon: Int, size: Dp, tint: Color) {
    Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(size))
}

/** Keep the destination visible beside the microphone, with no separate mic hit target. */
@Composable
private fun HomeMark(face: RailHome, talk: RailTalk, vertical: Boolean, glyph: Dp, palette: Palette) {
    val ink = palette.onRail.toColor()
    if (talk == RailTalk.IDLE) {
        RailIcon(face.icon, glyph, ink)
        return
    }
    val marks: @Composable () -> Unit = {
        RailIcon(face.icon, minOf(glyph, 36.dp), ink)
        val listening = talk == RailTalk.LISTENING
        val accent = palette.accent.toColor()
        val mic = Modifier.size(26.dp).clip(CircleShape)
        Box(
            if (listening) mic.background(accent) else mic.border(2.dp, accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            RailIcon(R.drawable.ic_mic, 18.dp, if (listening) palette.onAccent.toColor() else ink)
        }
    }
    if (vertical) Row(verticalAlignment = Alignment.CenterVertically) { marks() }
    else Column(horizontalAlignment = Alignment.CenterHorizontally) { marks() }
}

/**
 * A pinned app's own launcher icon, loaded off the main thread on first draw (nothing at startup); until it is there,
 * or when the app is gone, its initial in the same place, so nothing moves.
 */
@Composable
private fun AppMark(packageName: String, label: String, size: Dp, palette: Palette, images: DashboardImages) {
    val icon by produceState<ImageBitmap?>(null, packageName) { value = images.appIcon(packageName) }
    val loaded = icon
    if (loaded != null) {
        Image(loaded, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Monogram(label, size, palette)
    }
}

/** A pinned app's mark without its icon: its initial on a quiet disc. */
@Composable
private fun Monogram(label: String, size: Dp, palette: Palette) {
    Box(
        Modifier.size(size).clip(CircleShape).background(palette.onRail.toColor().copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label.take(1).uppercase(),
            color = palette.onRail.toColor(),
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

/** Draws the content, then covers its four corners with [color], so anything inside (an app's surface too) is rounded. */
private fun Modifier.roundedBy(color: Color, radius: Dp): Modifier = drawWithContent {
    drawContent()
    val r = radius.toPx()
    if (r <= 0f) return@drawWithContent
    val corners = Path().apply { addRect(Rect(Offset.Zero, size)) }
    val inside = Path().apply {
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                Rect(Offset.Zero, Size(size.width, size.height)),
                androidx.compose.ui.geometry.CornerRadius(r, r),
            ),
        )
    }
    drawPath(Path.combine(PathOperation.Difference, corners, inside), color)
}

@Composable
private fun PaneView(
    pane: PaneModel,
    model: SurfaceModel,
    state: DashboardState,
    environment: DashboardEnvironment,
    send: (SurfaceIntent) -> Unit,
    interactive: Boolean,
    reachable: Boolean,
    parked: Boolean,
    held: Boolean,
    preview: (() -> RectDp)?,
    motion: WindowMotion?,
    edge: CardEdge?,
) {
    // The attempt this host's view is bound to (kept while the pane is composed here): see AppPanePresenter.render.
    val bound = remember(pane.id) { mutableStateOf<Int?>(null) }
    val app = (pane.kind as? PaneKind.App)?.let { k ->
        val generation = state.apps.slots[pane.id]?.generation
        AppPanePresenter.render(
            pane.id, k.packageName, k.label, state.apps, interactive,
            boundHere = generation != null && bound.value == generation,
        ).let {
            when {
                parked -> it.withoutInput()
                held || preview != null || motion != null -> it.copy(transforming = true)
                else -> it
            }
        }
    }
    if (app != null && (app.show == AppPaneShow.LIVE || app.show == AppPaneShow.OFF)) {
        SideEffect { bound.value = app.generation }
        AppPaneView(pane, model, state, environment, send, app, reachable, parked, preview, motion)
        return
    }
    SideEffect { bound.value = null }
    val palette = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val density = LocalDensity.current.density
    val swapping = !state.editing && state.swapSource == pane.id
    val shape = RoundedCornerShape(Dash.windowCorner)
    val title = paneTitle(pane, environment)
    val changeLabel = stringResource(R.string.pane_replace)
    // Pressing a stopped tile, by touch, knob or screen reader, tries it again. Choosing a window to swap goes first.
    val retry = (pane.kind as? PaneKind.Tile)?.let { environment.tiles.retryOf(it.tileId) }?.takeIf { state.swapSource == null }
    val pressLabel = if (retry != null) stringResource(R.string.tile_stopped_retry) else title
    val tapAt = { x: Double, y: Double -> if (retry != null) retry() else send(SurfaceIntent.PaneTapped(pane.id, x, y)) }
    val tapMiddle = { tapAt(pane.bounds.width / 2, pane.bounds.height / 2) }
    // An app that is not running here has nothing to press.
    val keys = reachable && !parked && !held && pane.kind !is PaneKind.App
    val openMenu = LocalWindowMenu.current
    val input = when {
        // Don't advertise a target to accessibility before MotionGuard will let it receive the same tap.
        state.editing || parked || held || motion != null -> Modifier.clearAndSetSemantics { }
        !interactive -> Modifier
        else -> Modifier
            // The gesture keeps what it was started with, so it starts anew when a press means something else.
            .pressable(
                pane.id to (retry != null), interaction, { o -> tapAt((o.x / density).toDouble(), (o.y / density).toDouble()) },
            ) {
                send(SurfaceIntent.PaneLongPressed(pane.id))
            }
            .semantics {
                // The window by its name first, then what is in it.
                contentDescription = title
                isTraversalGroup = true
                role = Role.Button
                onClick(pressLabel) { tapMiddle(); true }
                onLongClick(changeLabel) { send(SurfaceIntent.PaneLongPressed(pane.id)); true }
            }
            .then(
                when {
                    !keys -> Modifier
                    openMenu == null -> Modifier.keyboardPress(shape, tapMiddle)
                    else -> Modifier.keyboardPress(shape, onHold = { openMenu(pane.id) }, onPress = tapMiddle)
                },
            )
    }
    // Over a wallpaper the windows let a little of it through; text stays on a nearly solid surface.
    val paneAlpha = if (wallpaperShows(state.document.theme.wallpaper, palette)) PANE_ALPHA_OVER_WALLPAPER else 1f
    val color = palette.surface.toColor().copy(alpha = paneAlpha)
    Box(
        Modifier
            .place(pane, parked, front = motion?.front == pane.id)
            .surfaceMotion(pane, preview, null)
            .travelling(motion, pane, color, edge)
            .then(input)
            .clip(shape)
            .background(color)
            .then(if (swapping) Modifier.border(3.dp, palette.accent.toColor(), shape) else Modifier)
            .indication(interaction, ripple()),
    ) {
        when (val kind = pane.kind) {
            is PaneKind.Tile -> CompositionLocalProvider(
                LocalTileTap provides tapAt.takeIf { keys },
                LocalDensity provides tileDensity(environment.tileRoom(kind.tileId), pane, state.document.theme.textScale),
            ) {
                environment.tiles[kind.tileId].Content(
                    TileContext(
                        pane = pane.id,
                        tileId = kind.tileId,
                        config = kind.config,
                        widthDp = pane.bounds.width.toFloat(),
                        heightDp = pane.bounds.height.toFloat(),
                        iconScale = state.document.theme.iconScale.toFloat(),
                    ),
                )
            }

            is PaneKind.External -> ExplainedPane(
                kind.label, stringResource(R.string.pane_external_body), R.drawable.ic_window,
            )

            is PaneKind.App -> ExplainedPane(
                kind.label,
                when (app?.show) {
                    AppPaneShow.ELSEWHERE -> app.elsewhereLabel ?: stringResource(R.string.app_pane_elsewhere)
                    AppPaneShow.STARTING -> stringResource(R.string.app_pane_starting)
                    else -> stringResource(R.string.app_pane_preview)
                },
                R.drawable.ic_window,
            )

            PaneKind.Empty -> EmptyPane()
        }

    }
}

@Composable
internal fun tileDensity(least: DpSize?, pane: PaneModel, documentScale: Double): Density {
    val here = LocalDensity.current
    val scale = if (least == null) here.fontScale
    else TextScaling.inWindow(here.fontScale, documentScale, pane.bounds.width, pane.bounds.height, least)
    return remember(here, scale) { if (scale == here.fontScale) here else Density(here.density, scale) }
}

private fun Modifier.place(pane: PaneModel, parked: Boolean, front: Boolean = false): Modifier =
    layoutId(if (parked) Parked(pane.bounds) else pane.bounds)
        .zIndex(if (front) FRONT_Z else WINDOW_Z)

/**
 * A running (or "App windows is off") app window. The app is drawn at `:core`'s surface rectangle (the cell minus its
 * compat profile's insets) with no gutter, so it sees exactly the size `:core` solved; the app gets its own touches.
 * Its corners are covered to the same radius as every other window. In edit mode the usual controls are drawn over
 * it and take the touches. While [parked] (minimized, or behind another app or a full screen window) it is outside the
 * surface: no touch, focus or accessibility service reaches it, and [withoutInput] refuses Back. The buttons drawn with
 * an app (App windows is off, a covered app's Back) take no keyboard focus either unless they are [reachable].
 */
@Composable
private fun AppPaneView(
    pane: PaneModel,
    model: SurfaceModel,
    state: DashboardState,
    environment: DashboardEnvironment,
    send: (SurfaceIntent) -> Unit,
    app: AppPaneRender,
    reachable: Boolean,
    parked: Boolean,
    preview: (() -> RectDp)?,
    motion: WindowMotion?,
) {
    val palette = LocalPalette.current
    val b = pane.bounds
    val sf = pane.surface
    val shape = RoundedCornerShape(Dash.windowCorner)
    // Over a wallpaper the field between windows is a picture, so a solid corner would show: leave the app square.
    val corner = if (LocalWorkspace.current?.immersive == true || wallpaperShows(
            state.document.theme.wallpaper,
            palette
        )
    ) 0.dp else Dash.windowCorner
    Box(
        Modifier
            .place(pane, parked, front = motion?.front == pane.id)
            .surfaceMotion(pane, preview, motion)
            .then(
                if (state.editing || parked || pane.id in model.hidden) Modifier.clearAndSetSemantics { }
                else Modifier.semantics {
                    contentDescription = app.label
                    isTraversalGroup = true
                },
            )
            .then(if (parked || !reachable) Modifier.outOfReach() else Modifier)
            .roundedBy(palette.background.toColor(), corner)
            .background(palette.surface.toColor())
            .then(
                if (!state.editing && state.swapSource == pane.id) Modifier.border(
                    3.dp,
                    palette.accent.toColor(),
                    shape
                ) else Modifier
            ),
    ) {
        Box(
            Modifier.fillMaxSize().padding(sf.insetIn(b)).previewCrop(b, preview, model.content),
        ) {
            environment.appPanes.Content(app, pane, model.profile, send)
        }
        if (!state.editing && state.swapSource != null) {
            Box(
                Modifier.fillMaxSize().pointerInput(pane.id) {
                    detectTapGestures { send(SurfaceIntent.PaneTapped(pane.id, b.width / 2, b.height / 2)) }
                },
            )

        }
    }
}

/** What [cell] leaves free around this surface, on the sides `:core` means in every language. */
internal fun RectDp.insetIn(cell: RectDp): PaddingValues = PaddingValues.Absolute(
    left = (x - cell.x).coerceAtLeast(0.0).toFloat().dp,
    top = (y - cell.y).coerceAtLeast(0.0).toFloat().dp,
    right = (cell.right - right).coerceAtLeast(0.0).toFloat().dp,
    bottom = (cell.bottom - bottom).coerceAtLeast(0.0).toFloat().dp,
)

@Composable
internal fun paneTitle(pane: PaneModel, environment: DashboardEnvironment): String = kindTitle(pane.kind, environment)

@Composable
private fun kindTitle(kind: PaneKind, environment: DashboardEnvironment): String = when (kind) {
    is PaneKind.Tile -> stringResource(environment.tiles[kind.tileId].title)
    is PaneKind.App -> kind.label
    is PaneKind.External -> kind.label
    PaneKind.Empty -> stringResource(R.string.pane_empty)
}

/** An empty window: one obvious thing to do. The whole window is the target. */
@Composable
private fun EmptyPane() {
    val palette = LocalPalette.current
    Box(Modifier.fillMaxSize().padding(Dash.space3), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space3),
        ) {
            Box(
                Modifier.size(64.dp).clip(Dash.control).background(palette.surfaceRaised.toColor()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_add), contentDescription = null,
                    tint = palette.onSurface.toColor(), modifier = Modifier.size(30.dp),
                )
            }
            Text(
                stringResource(R.string.pane_empty_hint),
                style = MaterialTheme.typography.titleMedium,
                color = palette.onSurfaceMuted.toColor(),
                textAlign = TextAlign.Center,
                maxLines = labelLines(),
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Use the same drop geometry from the small handle and the full edit target. */
internal fun Modifier.moveWindow(id: PaneId, origin: RectDp, mover: PaneMover?, haptics: HapticFeedback?): Modifier {
    if (mover == null) return this
    return pointerInput(mover, id, origin) {
        fun x(o: Offset) = origin.x + o.x / density
        fun y(o: Offset) = origin.y + o.y / density
        try {
            detectDragGestures(
                onDragStart = { mover.begin(id, x(it), y(it)) },
                onDragEnd = { mover.release(id) },
                onDragCancel = { mover.cancel(id) },
            ) { change, _ ->
                change.consume()
                if (mover.move(id, x(change.position), y(change.position))) {
                    haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
            }
        } finally {
            // A running app may become covered and lose its handle mid-gesture.
            mover.cancel(id)
        }
    }
}

/** One transparent target per window: tap to select, drag to move. Neither a tile nor a live app gets the gesture. */
@Composable
private fun EditOverlay(
    pane: PaneModel,
    title: String,
    picked: PaneId?,
    swapSource: PaneId?,
    modifier: Modifier,
    enabled: Boolean,
    moving: Boolean,
    preview: (() -> RectDp)?,
    lifted: Boolean,
    mover: PaneMover?,
    haptics: HapticFeedback?,
    focus: FocusRequester?,
    onTap: () -> Unit,
) {
    val palette = LocalPalette.current
    val active = (swapSource ?: picked) == pane.id
    val action = stringResource(
        when {
            swapSource == pane.id -> R.string.swap_cancel_hint
            swapSource != null -> R.string.swap_here
            active -> R.string.edit_deselect_window
            else -> R.string.edit_select_window
        },
    )
    val shape = RoundedCornerShape(Dash.windowCorner)
    val interaction = remember { MutableInteractionSource() }
    // A contrasting inner keyline keeps the accent visible even over a live app of the same colour.
    val outline = if (moving) Modifier else if (active) {
        Modifier.border(3.dp, palette.accent.toColor(), shape).border(4.dp, palette.onAccent.toColor(), shape)
    } else {
        Modifier.border(1.dp, palette.outline.toColor(), shape)
    }
    val drag = Modifier.moveWindow(pane.id, pane.bounds, mover, haptics)
    // Always in the chain, so lifting the window does not rebuild the modifiers its drag is running in.
    val dim = if (lifted) palette.background.toColor().copy(alpha = 0.5f) else Color.Transparent
    Box(
        // The empty recognizer keeps touches from the window underneath while this is not enabled.
        Modifier.layoutId(pane.bounds).surfaceMotion(pane, preview, null).pointerInput(Unit) {}.clip(shape).background(dim)
            .focusRing(interaction, palette.onSurface.toColor(), shape).then(outline).then(drag)
            .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .clickable(
                interaction, LocalIndication.current,
                enabled = enabled, role = Role.Button, onClickLabel = action, onClick = onTap,
            )
            .semantics {
                contentDescription = title
                selected = active
            }.then(modifier),
        contentAlignment = if (swapSource == null) Alignment.TopCenter else Alignment.Center,
    ) {
        if (swapSource != null) {
            Column(
                Modifier.padding(Dash.space2).clip(Dash.control).background(palette.surfaceRaised.toColor())
                    .padding(horizontal = Dash.space3, vertical = Dash.space2),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    title, style = MaterialTheme.typography.titleMedium,
                    color = palette.onSurface.toColor(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    action, style = MaterialTheme.typography.labelLarge,
                    color = palette.onSurface.toColor(), textAlign = TextAlign.Center, maxLines = 2,
                )
            }
        } else if (enabled && !moving && !lifted) {
            EditPaneBadge(title, selected = active, movable = mover != null)
        }
    }
}

/**
 * Anchor one row to the selected window. The anchor is in profile dp; the row is in host dp.
 * A small cell can borrow width from its neighbours, never from the rail.
 */
internal fun editActionBounds(
    model: SurfaceModel, pane: RectDp, bar: EditBarInset?, scale: Float, width: Dp, height: Dp, count: Int = 4,
): RectDp {
    val hostWidth = width.value.toDouble()
    val hostHeight = height.value.toDouble().takeIf { it.isFinite() } ?: model.heightDp * scale
    val padX = (hostWidth - model.widthDp * scale) / 2
    val padY = (hostHeight - model.heightDp * scale) / 2
    val area = arrangeArea(model, bar, scale, hostWidth, hostHeight)
    val margin = Dash.space2.value.toDouble()
    val size = Dash.CAR_TARGET.value.toDouble()
    val rowWidth = minOf(count * size, area.width)
    val inset = minOf(margin, (area.width - rowWidth) / 2)
    val x = padX + (pane.x + pane.width / 2) * scale - rowWidth / 2
    val atTop = bar?.atTop ?: (model.rail.dock == DockPosition.BOTTOM)
    val room = (bar?.heightDp ?: 0f).toDouble() * scale
    val top = area.y
    val bottom = area.bottom
    val paneTop = maxOf(top, padY + pane.y * scale)
    val paneBottom = minOf(bottom, padY + pane.bottom * scale)
    val y = when {
        // Use the empty letterbox beside the edit bar before covering any part of a scaled preview.
        padY >= room + size + margin -> if (atTop) padY - margin - size else hostHeight - padY + margin
        // Don't cover the only tappable part of a shallow window. Use the farther edge instead.
        paneBottom - paneTop < size + Dash.TARGET.value + margin ->
            if (bottom - paneBottom > paneTop - top) bottom - margin - size else top + margin
        atTop -> paneBottom - size - margin
        else -> paneTop + margin
    }
    return RectDp(
        x.coerceIn(area.x + inset, maxOf(area.x + inset, area.right - inset - rowWidth)),
        y.coerceIn(top, maxOf(top, bottom - size)), rowWidth, size,
    )
}

/** A square control with an icon, a content description and, where there is room, its name under the icon. */
@Composable
fun ControlButton(
    @DrawableRes icon: Int,
    description: String,
    size: Dp,
    modifier: Modifier = Modifier,
    label: String? = null,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .size(size)
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .focusRing(interaction, palette.onSurface.toColor(), Dash.control)
            .clickable(
                interaction, LocalIndication.current, role = Role.Button, onClickLabel = description, onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painterResource(icon), contentDescription = null,
            tint = palette.onSurface.toColor(), modifier = Modifier.size(if (label != null) 26.dp else size * 0.46f),
        )
        if (label != null) {
            // The line follows the size the text ends up with, so two of them fit under the icon.
            val style = MaterialTheme.typography.labelLarge.copy(lineHeight = TextUnit.Unspecified)
            Text(
                label,
                style = style,
                color = palette.onSurface.toColor(),
                textAlign = TextAlign.Center,
                // One word stays on one line: broken over two it would be harder to read than smaller.
                maxLines = if (' ' in label) 2 else 1,
                overflow = TextOverflow.Clip,
                // The button is a square: a large text size is followed as far as the name still fits whole.
                autoSize = TextAutoSize.StepBased(7.sp, style.fontSize),
                modifier = Modifier.padding(start = 2.dp, top = 2.dp, end = 2.dp),
            )
        }
    }
}

private const val PANE_ALPHA_OVER_WALLPAPER = 0.9f

/** The expanding or restoring window is above its neighbours but never over the rail. */
private const val WINDOW_Z = -0.3f
private const val FRONT_Z = -0.2f

/** In host dp: how near an edge docks a window, how far a drag goes first. */
private const val EDGE_DP = 48.0
private const val LIFT_DP = 24.0

/** Longer than a save takes. After it, a divider the editor refused to move is drawn where it still is. */
private const val SAVE_WAIT_MILLIS = 1_200L

/** Longer than edit mode takes to open. */
private const val MENU_WAIT_MILLIS = 1_000L
