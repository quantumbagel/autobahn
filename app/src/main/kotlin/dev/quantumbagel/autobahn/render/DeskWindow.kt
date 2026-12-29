// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import android.graphics.Rect as PixelRect
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPanePresenter
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.tiles.ExplainedPane
import dev.quantumbagel.autobahn.tiles.TileContext
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How a window laid out at [home] is drawn where it is [now]. What the app shows keeps its size and, as far as its window lets it, its
 * place: a smaller window cuts it off at the far side, and in a larger one the new room is empty paper.
 */
internal data class Drawn(val now: RectDp, val home: RectDp) {
    /** How far the app's picture is from the window's own corner. */
    private fun room(more: Double, home: Double, now: Double) = if (more > 0.5) (home - now).coerceIn(0.0, more) else 0.0

    val insetX: Double get() = room(now.width - home.width, home.x, now.x)
    val insetY: Double get() = room(now.height - home.height, home.y, now.y)

    /** From where the app is laid out to where it is drawn. */
    val shiftX: Double get() = now.x + insetX - home.x
    val shiftY: Double get() = now.y + insetY - home.y

    /** What there is to see of the app, in its own dp; null when that is all of it. */
    val part: Size?
        get() = Size(minOf(now.width, home.width).toFloat(), minOf(now.height, home.height).toFloat())
            .takeIf { it.width < home.width - 0.01 || it.height < home.height - 0.01 }
}

/** The corners of a window. Where two sides lie at the display's own edge the glass has a corner already. */
internal fun corners(r: RectDp, width: Double, height: Double, radius: Float): RoundRect {
    val (l, t, e, b) = listOf(r.x < 1, r.y < 1, r.right > width - 1, r.bottom > height - 1)
    fun at(a: Boolean, c: Boolean) = if (a && c) CornerRadius.Zero else CornerRadius(radius)
    return RoundRect(Rect(0f, 0f, 0f, 0f), at(l, t), at(e, t), at(e, b), at(l, b))
}

/** The set on screen is not all there is to see. [covered]: its picture stands for it, so only the app goes on. */
internal class Far(val strip: Strip, val plan: FarPlan, val covered: Boolean)

/**
 * One window of the desk. It is measured once, at [PaneModel.bounds], and [desk] says where it is drawn, every frame and without
 * composing or laying out anything. [parked]: open but not on screen, so it stays as it is, out of sight.
 */
@Composable
internal fun DeskWindow(
    pane: PaneModel,
    model: SurfaceModel,
    state: DashboardState,
    environment: DashboardEnvironment,
    desk: Desk,
    send: (SurfaceIntent) -> Unit,
    interactive: Boolean,
    parked: Boolean,
    far: Far? = null,
    /** How the app looked when it was last seen, to stand for it while it wakes. */
    last: Pictures.Picture? = null,
) {
    val bound = remember(pane.id) { mutableStateOf<Int?>(null) }
    val kind = pane.kind as? PaneKind.App
    val app = kind?.let { k ->
        val generation = state.apps.slots[pane.id]?.generation
        AppPanePresenter.render(
            pane.id, k.packageName, k.label, state.apps, interactive, boundHere = generation != null && bound.value == generation,
        ).let { if (parked) it.withoutInput() else it }
    }
    val live = app != null && (app.show == AppPaneShow.LIVE || app.show == AppPaneShow.OFF)
    SideEffect { bound.value = if (live) app.generation else null }
    if (parked && !live) return
    // Until its first frame an app that wakes has nothing to show, and only its view knows when that is there.
    val resize = LocalResizeViews.current
    var waking by remember(pane.id) { mutableStateOf(live && last != null) }
    if (waking) LaunchedEffect(pane.id) {
        withTimeoutOrNull(WAKES_MS) { while (resize?.get(pane.id)?.state !is HostState.Interactive) withFrameNanos { } }
        waking = false
    }
    if (state.apps.slots[pane.id]?.state == PaneState.FAILED && waking) SideEffect { waking = false }
    val asleep by animateFloatAsState(if (waking) 1f else 0f, if (waking) snap() else tween(120), label = "wakes")

    val palette = LocalPalette.current
    val density = LocalDensity.current.density
    val field = palette.background.toColor()
    val paper = palette.surface.toColor()
    val title = paneTitle(pane, environment)
    val views = LocalResizeViews.current
    fun drawn() = Drawn(if (parked) pane.bounds else desk.pose(pane.id) ?: pane.bounds, pane.bounds)

    /** The picture that covers an app while it gets another size stands where the app stood: as if the window were still laid out there. */
    fun keepPicture(d: Drawn) {
        val view = views?.get(pane.id)?.takeIf { it.isCovered } ?: return
        val old = Drawn(d.now, desk.pictured[pane.id] ?: return)
        view.placePicture(((old.insetX - d.insetX) * density).toFloat(), ((old.insetY - d.insetY) * density).toFloat())
    }

    // The app's surface lies behind our window. Cut off there too, it can't show through a neighbour's.
    if (live && !parked) LaunchedEffect(pane.id, pane.bounds, density, views) {
        var last: AppPaneController? = null
        snapshotFlow { drawn().part }.collect { part ->
            last = views?.get(pane.id) ?: last
            last?.crop(part?.let { PixelRect(0, 0, (it.width * density).roundToInt(), (it.height * density).roundToInt()) })
        }
    }
    Box(
        Modifier
            .layoutId(if (parked) ParkedAt(pane.bounds) else pane.bounds)
            .graphicsLayer {
                val d = drawn()
                if (parked || far == null) {
                    translationX = (d.shiftX * density).toFloat()
                    translationY = (d.shiftY * density).toFloat()
                } else {
                    val spot = far.strip.spot(far.strip.current, far.plan)
                    val c = far.plan.content
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = spot.scale.toFloat()
                    scaleY = spot.scale.toFloat()
                    translationX = ((spot.x + (d.home.x + d.shiftX - c.x) * spot.scale - d.home.x) * density).toFloat()
                    translationY = ((spot.y + (d.home.y + d.shiftY - c.y) * spot.scale - d.home.y) * density).toFloat()
                    alpha = if (far.covered) 0f else 1f
                }
            }
            .then(
                if (parked || !interactive || far != null) Modifier.clearAndSetSemantics { }.outOfReach()
                else Modifier.semantics {
                    contentDescription = title
                    isTraversalGroup = true
                },
            )
            .drawWithContent {
                val d = drawn()
                keepPicture(d)
                window(d, density, paper, field, desk.shade(pane.id), model.widthDp, model.heightDp, round = far != null) {
                    if (asleep > 0f) picture(Rect(Offset.Zero, size), last, paper, asleep)
                }
            },
    ) {
        Box(Modifier.fillMaxSize().padding(pane.surface.insetIn(pane.bounds))) {
            when {
                live -> environment.appPanes.Content(app, pane, model.profile, send)
                pane.kind is PaneKind.Tile -> TileWindow(pane, title, state, environment, interactive && !parked && far == null, send) {
                    environment.tiles[pane.kind.tileId].Content(
                        TileContext(
                            pane.id, pane.kind.tileId, pane.kind.config, pane.bounds.width.toFloat(), pane.bounds.height.toFloat(),
                            state.document.theme.iconScale.toFloat(),
                        ),
                    )
                }

                // A picture of the desk says which app it is, as the set view does.
                app != null && app.show != AppPaneShow.ELSEWHERE && app.show != AppPaneShow.STARTING -> Column(
                    Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    AppFace(kind.packageName, environment.images, 72.dp)
                    Text(app.label, style = MaterialTheme.typography.headlineSmall, color = palette.onSurface.toColor(), textAlign = TextAlign.Center, maxLines = 2)
                }

                app != null -> ExplainedPane(
                    app.label,
                    if (app.show == AppPaneShow.STARTING) stringResource(R.string.app_pane_starting) else app.elsewhereLabel ?: stringResource(R.string.app_pane_elsewhere),
                    R.drawable.ic_window,
                )

                else -> ExplainedPane(title, stringResource(R.string.pane_external_body), R.drawable.ic_window)
            }
        }
    }
}

/** One of ours: a press anywhere in it is the tile's, at its exact place, and a stopped one is tried again. */
@Composable
private fun TileWindow(
    pane: PaneModel, title: String, state: DashboardState, environment: DashboardEnvironment, enabled: Boolean, send: (SurfaceIntent) -> Unit, content: @Composable () -> Unit,
) {
    val id = (pane.kind as PaneKind.Tile).tileId
    val retry = environment.tiles.retryOf(id)
    val density = LocalDensity.current.density
    val interaction = remember { MutableInteractionSource() }
    val tapAt = { x: Double, y: Double -> if (retry != null) retry() else send(SurfaceIntent.PaneTapped(pane.id, x, y)) }
    val middle = { tapAt(pane.bounds.width / 2, pane.bounds.height / 2) }
    val label = if (retry != null) stringResource(R.string.tile_stopped_retry) else title
    Box(
        Modifier.fillMaxSize().then(
            if (!enabled) Modifier
            else Modifier.pressable(pane.id to (retry != null), interaction, { o -> tapAt((o.x / density).toDouble(), (o.y / density).toDouble()) }) {}
                .semantics {
                    contentDescription = title
                    role = Role.Button
                    onClick(label) { middle(); true }
                }
                .keyboardPress(RoundedCornerShape(WINDOW_CORNER), middle),
        ),
    ) {
        CompositionLocalProvider(
            LocalTileTap provides tapAt.takeIf { enabled },
            LocalDensity provides tileDensity(environment.tileRoom(id), pane, state.document.theme.textScale), content = content,
        )
    }
}

/** The `layoutId` of a window that is open but not shown: measured as at [rect], placed far outside. */
internal data class ParkedAt(val rect: RectDp)

private fun ContentDrawScope.window(d: Drawn, density: Float, paper: Color, field: Color, shade: Float, width: Double, height: Double, round: Boolean, over: DrawScope.() -> Unit) {
    val left = (-d.insetX * density).toFloat()
    val top = (-d.insetY * density).toFloat()
    val w = (d.now.width * density).toFloat()
    val h = (d.now.height * density).toFloat()
    if (w < 1f || h < 1f) return
    val content = this
    clipRect(left, top, left + w, top + h) {
        drawRect(paper, Offset(left, top), Size(w, h))
        content.drawContent()
        over()
        if (shade > 0.004f) drawRect(field.copy(alpha = shade), Offset(left, top), Size(w, h))
        // The corners are ours, over the app: its own surface is square.
        val radius = CornerRadius(WINDOW_CORNER.toPx())
        val shape = if (round) RoundRect(Rect(0f, 0f, 0f, 0f), radius) else corners(d.now, width, height, WINDOW_CORNER.toPx())
        val hole = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(left, top, left + w, top + h))
            addRoundRect(shape.copy(left = left, top = top, right = left + w, bottom = top + h))
        }
        drawPath(hole, field)
    }
}

internal val WINDOW_CORNER = 16.dp

/** An app that takes longer to wake says so itself. */
private const val WAKES_MS = 2_500L

/** How much of the field lies over a window that would go if the line were let go now. */
internal fun Desk.shade(id: PaneId): Float = (run?.leaving()?.get(id) ?: 0f) * 0.66f
