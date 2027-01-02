// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import android.graphics.Rect as PixelRect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPanePresenter
import dev.quantumbagel.autobahn.panes.AppPaneShow
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/**
 * How a window laid out at [home] is drawn where it is [now]. What the app shows keeps its size and, as far as its window lets it, its
 * place: a smaller window cuts it off at the far side, and in a larger one the new room is empty paper. On the way to a smaller size it is the
 * field instead, which nobody sees: paper would be a white window for a moment.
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
    parked: Boolean,
    switchedSets: Boolean,
    far: Far? = null,
    /** How the app looked when it was last seen, to stand for it while it wakes. Asked while drawing. */
    last: () -> Pictures.Picture? = { null },
) {
    val bound = remember(pane.id) { mutableStateOf<Int?>(null) }
    val kind = pane.kind as? PaneKind.App
    val app = kind?.let { k ->
        val generation = state.apps.slots[pane.id]?.generation
        AppPanePresenter.render(
            pane.id, k.packageName, k.label, state.apps, boundHere = generation != null && bound.value == generation,
        ).let { if (parked) it.withoutInput() else it }
    }
    val live = app != null && (app.show == AppPaneShow.LIVE || app.show == AppPaneShow.OFF)
    SideEffect { bound.value = if (live) app.generation else null }
    if (parked && !live) return
    // Until its first frame an app that wakes has nothing to show, and only its view knows when that is there. The view is asked while
    // drawing: on the way back to the front a frame is drawn before anything is composed.
    val views = LocalResizeViews.current
    fun wakes() = views?.get(pane.id)?.isWaking == true
    val asleep = remember(pane.id) { Animatable(0f) }
    LaunchedEffect(pane.id, views) { snapshotFlow { wakes() }.collectLatest { if (it) asleep.snapTo(1f) else asleep.animateTo(0f, tween(120)) } }

    val palette = LocalPalette.current
    val density = LocalDensity.current.density
    val field = palette.background.toColor()
    val paper = palette.surface.toColor()
    val title = paneTitle(pane, environment)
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
    val held = !parked && desk.arranging.taken?.let { it.id == pane.id && it.held } == true
    Box(
        Modifier
            // The one in the hand is over the others, and all of them under what is ours.
            .zIndex(if (held) -0.5f else -1f)
            .layoutId(if (parked) ParkedAt(pane.bounds) else pane.bounds)
            .graphicsLayer {
                val d = drawn()
                if (parked || far == null) {
                    translationX = (d.shiftX * density).toFloat()
                    translationY = (d.shiftY * density).toFloat()
                } else {
                    val from = far.strip.opening?.takeIf { it.first == kind?.packageName }?.second
                    val spot = if (from == null) far.strip.spot(far.strip.current, far.plan) else {
                        // The grid and this window share one spring, including when the transition reverses.
                        val z = far.strip.zoom.value.coerceIn(0.0, 1.0)
                        val s = mix(1.0, minOf(from.width / d.home.width, from.height / d.home.height), z)
                        val x = mix(d.home.x + d.home.width / 2, from.x + from.width / 2, z)
                        val y = mix(d.home.y + d.home.height / 2, from.y + from.height / 2, z)
                        Spot(x - (d.home.x - far.plan.content.x + d.home.width / 2) * s,
                            y - (d.home.y - far.plan.content.y + d.home.height / 2) * s, s)
                    }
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
                if (parked || far != null || desk.arranging.on) Modifier.clearAndSetSemantics { }.outOfReach()
                else Modifier.semantics {
                    contentDescription = title
                    isTraversalGroup = true
                },
            )
            .drawWithContent {
                val d = drawn()
                keepPicture(d)
                window(d, density, paper, if (desk.run == null && !desk.arranging.loose) field else paper, field, desk.shade(pane.id), model.widthDp, model.heightDp, round = far != null, palette.onSurface.toColor().takeIf { held && far == null }) {
                    // A shared app can go from a narrow split to a whole set. Keep the same image
                    // that was under the finger until Android has drawn the app at that size.
                    val resizing = switchedSets && !parked && app?.show == AppPaneShow.LIVE && views?.get(pane.id)?.canShowResizePreview == true
                    val left = if (resizing || wakes()) 1f else asleep.value
                    if (left > 0f) last()?.let { still(Rect(Offset.Zero, size), it, left) }
                }
            },
    ) {
        Box(Modifier.fillMaxSize().padding(pane.surface.insetIn(pane.bounds))) {
            when {
                live -> environment.appPanes.Content(app, pane, model.profile, send)
                pane.kind is PaneKind.Tile -> TileWindow(pane, title, !parked && far == null, send) {
                    environment.tile(pane.kind.tileId)?.content?.invoke(pane.id)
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

/** One of ours: a press anywhere in it is the tile's. */
@Composable
private fun TileWindow(pane: PaneModel, title: String, enabled: Boolean, send: (SurfaceIntent) -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current.density
    val interaction = remember { MutableInteractionSource() }
    val tapAt = { x: Double, y: Double -> send(SurfaceIntent.PaneTapped(pane.id, x, y)) }
    val middle = { tapAt(pane.bounds.width / 2, pane.bounds.height / 2) }
    Box(
        Modifier.fillMaxSize().then(
            if (!enabled) Modifier
            else Modifier.pressable(pane.id, interaction, { o -> tapAt((o.x / density).toDouble(), (o.y / density).toDouble()) }) {}
                .semantics {
                    contentDescription = title
                    role = Role.Button
                    onClick(title) { middle(); true }
                }
                .keyboardPress(RoundedCornerShape(WINDOW_CORNER), middle),
        ),
    ) { content() }
}

/** The `layoutId` of a window that is open but not shown: measured as at [rect], placed far outside. */
internal data class ParkedAt(val rect: RectDp)

private fun ContentDrawScope.window(d: Drawn, density: Float, paper: Color, room: Color, field: Color, shade: Float, width: Double, height: Double, round: Boolean, mark: Color?, over: DrawScope.() -> Unit) {
    val left = (-d.insetX * density).toFloat()
    val top = (-d.insetY * density).toFloat()
    val w = (d.now.width * density).toFloat()
    val h = (d.now.height * density).toFloat()
    if (w < 1f || h < 1f) return
    val content = this
    clipRect(left, top, left + w, top + h) {
        drawRect(room, Offset(left, top), Size(w, h))
        if (room != paper) drawRect(paper)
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
        if (mark != null) 3.dp.toPx().let { drawRoundRect(mark, Offset(left + it / 2, top + it / 2), Size(w - it, h - it), CornerRadius(radius.x - it / 2), Stroke(it)) }
    }
}

internal val WINDOW_CORNER = 16.dp

/** How much of the field lies over a window: while the windows are arranged, and more if it would go if it were let go now. */
internal fun Desk.shade(id: PaneId): Float {
    val going = if (arranging.taken?.let { it.id == id && it.aim?.drop == null && it.aim != null } == true) 1f else run?.leaving()?.get(id) ?: 0f
    return maxOf(going * 0.66f, arranging.out.value.toFloat() * DIMMED)
}

private const val DIMMED = 0.6f
