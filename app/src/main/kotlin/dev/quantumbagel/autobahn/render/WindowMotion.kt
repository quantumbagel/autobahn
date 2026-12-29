// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.zIndex
import dev.quantumbagel.autobahn.core.edit.DividerSpan
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.ui.settle

// How windows get from one arrangement to the next. Only drawing moves: every window has its final size and place from
// the first frame, so nothing is measured again on the way and a hosted app is resized once.

internal const val REFLOW_MILLIS = 240
internal const val EXPAND_MILLIS = 260
internal const val SHRINK_MILLIS = 220

/** A window as it is drawn at one moment, in profile dp. */
internal data class Pose(val rect: RectDp, val alpha: Float = 1f) {
    fun isAt(other: Pose): Boolean = rect.approximately(other.rect, 0.5) && alpha >= other.alpha - 0.01f
}

internal fun between(from: Pose, to: Pose, shown: Float): Pose {
    fun mix(a: Double, b: Double) = a + (b - a) * shown
    val a = from.rect
    val b = to.rect
    return Pose(
        RectDp(mix(a.x, b.x), mix(a.y, b.y), mix(a.width, b.width), mix(a.height, b.height)),
        from.alpha + (to.alpha - from.alpha) * shown,
    )
}

/** What decides whether two arrangements are the same windows in other places. [full] is the one that fills the screen. */
internal data class WindowScene(
    val profile: DisplayProfile,
    val dock: DockPosition,
    val screen: String?,
    val contents: Map<PaneId, PaneContent>,
    val full: PaneId?,
    val panes: List<PaneModel>,
)

/** The windows of this model that can be seen. [front] is the app switched to, if any. */
internal fun SurfaceModel.scene(front: PaneId? = null): WindowScene {
    val seen = panes.filterNot { it.offscreen }
    return WindowScene(
        profile, rail.dock, document.activeScreen, document.layout.panes.associate { it.id to it.content },
        full = front?.takeIf { seen.singleOrNull()?.id == it } ?: fullscreen, panes = seen,
    )
}

/**
 * One movement. [held] are windows that are gone from the new arrangement but stay drawn, still, until the one that
 * takes their room ([front]) has covered them.
 */
@Stable
internal class WindowMotion(
    private val from: Map<PaneId, Pose>,
    private val to: Map<PaneId, Pose>,
    val held: List<PaneModel>,
    val front: PaneId?,
    val millis: Int,
) {
    private val progress = Animatable(0f)

    /** Everything is drawn where it is. */
    var done: Boolean by mutableStateOf(false)
        private set

    fun moves(pane: PaneId): Boolean = pane in from

    /** Read it while drawing, not while composing. */
    fun pose(pane: PaneId): Pose? = from[pane]?.let { between(it, to.getValue(pane), progress.value) }

    suspend fun run() {
        progress.settle(still = false, millis)
        done = true
    }

    fun finish() {
        done = true
    }
}

/**
 * The movement from [before], drawn as [drawn] says, to [after]; null when it is not the same windows arranged anew or
 * another layout. Other content, another display or a moved rail are simply there.
 */
internal fun travel(before: WindowScene, after: WindowScene, drawn: (PaneModel) -> Pose = { Pose(it.bounds) }): WindowMotion? {
    if (before.profile != after.profile || before.dock != after.dock) return null
    if (before.screen != after.screen) return switched(before, after, drawn)
    if (before.contents != after.contents || (before.full != null && after.full != null)) return null
    val was = before.panes.associate { it.id to drawn(it) }
    // Minimized from full screen: nothing on screen is the same window as before.
    if (before.full != null && after.panes.none { it.id == before.full }) return null

    val from = LinkedHashMap<PaneId, Pose>()
    val to = LinkedHashMap<PaneId, Pose>()
    for (pane in after.panes) {
        val end = Pose(pane.bounds)
        // Around a window that shrinks back, the others are in their places already.
        val start = was[pane.id] ?: if (before.full != null) continue else arriving(pane.bounds)
        if (start.isAt(end)) continue
        from[pane.id] = start
        to[pane.id] = end
    }
    if (from.isEmpty()) return null
    val held = if (after.full == null) emptyList() else before.panes.filter { it.id != after.full }
    for (pane in held) {
        from[pane.id] = was.getValue(pane.id)
        to[pane.id] = was.getValue(pane.id)
    }
    return WindowMotion(
        from, to, held, front = after.full ?: before.full,
        millis = if (after.full != null) EXPAND_MILLIS else if (before.full != null) SHRINK_MILLIS else REFLOW_MILLIS,
    )
}

/**
 * To another layout. A window that is in both, the same app or the same tile, goes from its old place to its new one,
 * whatever its id is there; the others come up in their own places. What the new layout does not have is gone from the
 * first frame, like everything that closes.
 */
private fun switched(before: WindowScene, after: WindowScene, drawn: (PaneModel) -> Pose): WindowMotion? {
    val left = before.panes.toMutableList()
    val from = LinkedHashMap<PaneId, Pose>()
    val to = LinkedHashMap<PaneId, Pose>()
    for (pane in after.panes) {
        val content = after.contents[pane.id]
        // Exactly the same one first: of two clocks the one with these settings, not whichever comes first.
        val was = left.firstOrNull { before.contents[it.id] == content && content.isSomething }
            ?: left.firstOrNull { content.sameWindowAs(before.contents[it.id]) }
        if (was != null) left -= was
        val start = was?.let(drawn) ?: arriving(pane.bounds)
        val end = Pose(pane.bounds)
        if (start.isAt(end)) continue
        from[pane.id] = start
        to[pane.id] = end
    }
    if (from.isEmpty()) return null
    val millis = if (after.full != null) EXPAND_MILLIS else REFLOW_MILLIS
    return WindowMotion(from, to, held = emptyList(), front = after.full, millis)
}

private val PaneContent?.isSomething: Boolean get() = this != null && this != PaneContent.Empty

private fun PaneContent?.sameWindowAs(other: PaneContent?): Boolean = when (this) {
    is PaneContent.App -> other is PaneContent.App && packageName == other.packageName
    is PaneContent.Tile -> other is PaneContent.Tile && tileId == other.tileId
    else -> false
}

/** A window that was minimized or was not there: it comes up in its own place, not from somewhere it never was. */
private fun arriving(bounds: RectDp) = Pose(bounds.centred(bounds.width * 0.92, bounds.height * 0.92), alpha = 0f)

/**
 * What a surface last drew, so that the next movement starts from there, also halfway through one. Written only after a
 * composition was applied; not a snapshot state, because writing it must not draw again.
 */
internal class MotionStage {
    private var scene: WindowScene? = null
    private var motion: WindowMotion? = null
    private var still = true

    /** The way to [after], or null. A display that was [still] until now starts moving with the change after this one. */
    fun next(after: WindowScene, still: Boolean): WindowMotion? {
        val before = scene
        if (before == null || still || this.still) return null
        return Snapshot.withoutReadObservation { travel(before, after) { motion?.pose(it.id) ?: Pose(it.bounds) } }
    }

    fun drawn(scene: WindowScene, motion: WindowMotion?, still: Boolean) {
        this.scene = scene
        this.motion = motion
        this.still = still
    }
}

/** Split weights are affine in the one changed share, including nested splits (gaps are constant).
 * Solve a second point once, not on pointer events. Only graphics layers read the moving coordinate. */
internal class DividerProjection(
    private val span: DividerSpan, model: SurfaceModel, mapper: RenderModelMapper, private val gestures: ArrangeGestures,
) {
    private val other = DividerMove(span, if (span.firstDp < (span.minDp + span.maxDp) / 2) span.maxDp else span.minDp)
    private val end = mapper.build(model.document.with(other, model.profile), model.profile)

    private fun path(from: RectDp, to: RectDp): (() -> RectDp)? {
        if (from == to || other.deltaDp == 0.0) return null
        return {
            val dp = gestures.divider?.firstDp ?: span.firstDp
            between(Pose(from), Pose(to), ((dp - span.firstDp) / other.deltaDp).toFloat()).rect
        }
    }

    val panes = model.panes.associate { it.id to path(it.bounds, end.pane(it.id)!!.bounds) }
    val grips = model.dividers.associate { d -> d.ref to path(d.bounds, end.dividers.first { it.ref == d.ref }.bounds) }
}

/**
 * Keep the AndroidView measured at its committed size. Transform its live SurfaceView (and its cutout in the
 * host window) together, without taking a snapshot or redirecting the app's display to another surface.
 * Round both edges exactly as SolvedBox does, including when the dashboard is letterboxed.
 */
internal fun Modifier.surfaceMotion(pane: PaneModel, preview: (() -> RectDp)?, motion: WindowMotion?): Modifier {
    if (preview == null && motion == null) return this
    return graphicsLayer {
        val b = preview?.invoke() ?: motion?.pose(pane.id)?.rect ?: pane.bounds
        val src = pane.bounds.toPx(density.toDouble())
        val dst = b.toPx(density.toDouble())
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = (dst.left - src.left).toFloat()
        translationY = (dst.top - src.top).toFloat()
        scaleX = dst.width.toFloat() / src.width.coerceAtLeast(1)
        scaleY = dst.height.toFloat() / src.height.coerceAtLeast(1)
    }
}

/**
 * A Compose clip cuts the hole in our window, not the SurfaceView behind it. Crop only towards an outer
 * edge: extending even a few pixels under another hole can put one app's picture inside its neighbour.
 * Fully surrounded cells keep the fit transform.
 */
internal fun previewCropOrigin(to: RectDp, content: RectDp, horizontal: Boolean): TransformOrigin? = when {
    horizontal && to.right >= content.right - 0.5 -> TransformOrigin(0f, 0f)
    horizontal && to.x <= content.x + 0.5 -> TransformOrigin(1f, 0f)
    !horizontal && to.bottom >= content.bottom - 0.5 -> TransformOrigin(0f, 0f)
    !horizontal && to.y <= content.y + 0.5 -> TransformOrigin(0f, 1f)
    else -> null
}

internal fun Modifier.previewCrop(from: RectDp, preview: (() -> RectDp)?, content: RectDp): Modifier {
    if (preview == null) return this
    return clipToBounds().graphicsLayer {
        val to = preview()
        val x = to.width / from.width
        val y = to.height / from.height
        val pivot = previewCropOrigin(to, content, horizontal = x < y)
        transformOrigin = pivot ?: TransformOrigin.Center
        scaleX = if (pivot == null) 1f else (maxOf(x, y) / x).toFloat()
        scaleY = if (pivot == null) 1f else (maxOf(x, y) / y).toFloat()
    }
}

/** A window's edge while it moves in edit mode, in place of the one on its touch target. */
internal class CardEdge(val color: Color, val width: Dp)

/**
 * Draws this window as a card of [color] at its place on the way. The content keeps its final size, centred on the card
 * and cut to it. Where the window is touched, focused and measured does not change.
 */
internal fun Modifier.travelling(motion: WindowMotion?, pane: PaneModel, color: Color, edge: CardEdge?): Modifier {
    if (motion == null || !motion.moves(pane.id)) return this
    return drawWithCache {
        val path = Path()
        val paint = Paint()
        val corner = CornerRadius(Dash.windowCorner.toPx())
        // Half of it is cut off by the clip.
        val stroke = edge?.let { Stroke(it.width.toPx() * 2) }
        onDrawWithContent {
            val pose = motion.pose(pane.id) ?: return@onDrawWithContent drawContent()
            val left = ((pose.rect.x - pane.bounds.x) * density).toFloat()
            val top = ((pose.rect.y - pane.bounds.y) * density).toFloat()
            val card = Rect(
                left, top, left + (pose.rect.width * density).toFloat(), top + (pose.rect.height * density).toFloat(),
            )
            path.rewind()
            path.addRoundRect(RoundRect(card, corner))
            val fading = pose.alpha < 1f
            if (fading) drawIntoCanvas { it.saveLayer(card, paint.apply { alpha = pose.alpha.coerceIn(0f, 1f) }) }
            drawPath(path, color)
            clipPath(path) {
                translate(card.center.x - size.width / 2, card.center.y - size.height / 2) {
                    this@onDrawWithContent.drawContent()
                }
                if (edge != null && stroke != null) drawPath(path, edge.color, style = stroke)
            }
            if (fading) drawIntoCanvas { it.restore() }
        }
    }
}

/**
 * Over the windows while they move, when what is seen under a finger is not what is there. A touch ends the movement at
 * once and goes nowhere; the next one finds every window where it is drawn. The rail and open menus stay in use.
 */
@Composable
internal fun MotionGuard(motion: WindowMotion, area: RectDp) {
    Box(
        Modifier.layoutId(area).zIndex(GUARD_Z).pointerInput(motion) {
            awaitPointerEventScope {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                motion.finish()
            }
        },
    )
}

/** Over everything in its area. */
private const val GUARD_Z = 1f
