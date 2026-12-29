// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// Where a sheet or Talk sits beside the rail, and how it gets there. Movement is only drawn: a surface has its final
// size and place from the first frame, so every control works at once and no window behind it is measured again. There
// is no movement on the way out: Close, a restriction or a disconnect removes the pixels in the same frame. Only Apps
// goes back to Home when it is closed, as a picture ([SheetExit]): the sheet itself is gone just as fast.

/** Where a [SheetFrame] sits in the content area. None of them ever covers the rail. */
enum class SheetPlacement(internal val maxWidth: Dp, internal val tag: String) {
    /** Apps: at the Home end of the rail, as tall as its content. */
    APPS(472.dp, "sheet_apps"),

    /** The launcher and enabled app picker use all the room beside the tablet rail. */
    TABLET_APPS(Dp.Unspecified, "sheet_apps"),

    /** One task (a picker, a name, an app's options): like Apps, with room for longer rows. */
    TASK(520.dp, "sheet_task"),

    /** Overview: the whole content area, so there is no dimmed dashboard left to tap. */
    OVERVIEW(Dp.Unspecified, "sheet_overview");

    internal val fillsContent: Boolean get() = this == OVERVIEW || this == TABLET_APPS
}

/** Handles for tests, also as resource ids: the dimmed dashboard behind a sheet, and Talk's panel. */
internal const val TAG_SCRIM = "sheet_scrim"
internal const val TAG_TALK_PANEL = "talk_panel"

internal const val TALK_MILLIS = 180
private const val GROW_MILLIS = 220
private const val SHRINK_MILLIS = 140
private val SETTLE = CubicBezierEasing(0.2f, 0f, 0f, 1f)

// Critically damped: they take over the speed of a movement they interrupt and never pass their end. From rest a sheet
// is at 99 % of its size after 100 ms, and gone after 120 ms ([sizeOut]).
private val OUT_OF_HOME = spring(Spring.DampingRatioNoBouncy, stiffness = 1_200f, visibilityThreshold = 0.005f)
private val BACK_HOME = spring(Spring.DampingRatioNoBouncy, stiffness = 1_600f, visibilityThreshold = 0.005f)

/**
 * The corner of the content area at Home, the last slot of every rail. Absolute, like `:core`'s rail, which stays on its
 * side in right-to-left languages. Without a rail (a sheet over Settings) it is the middle of the bottom edge.
 */
internal fun homeCorner(dock: DockPosition?): BiasAbsoluteAlignment = when (dock) {
    DockPosition.START -> BiasAbsoluteAlignment(-1f, 1f)
    DockPosition.END, DockPosition.BOTTOM -> BiasAbsoluteAlignment(1f, 1f)
    DockPosition.TOP -> BiasAbsoluteAlignment(1f, -1f)
    null -> BiasAbsoluteAlignment(0f, 1f)
}

/** The rail's room, on the side `:core` draws it on in every language. */
internal fun RailEdge.room(): PaddingValues = when (dock) {
    DockPosition.START -> PaddingValues.Absolute(left = thickness)
    DockPosition.END -> PaddingValues.Absolute(right = thickness)
    DockPosition.TOP -> PaddingValues.Absolute(top = thickness)
    DockPosition.BOTTOM -> PaddingValues.Absolute(bottom = thickness)
    null -> PaddingValues()
}

/** No movement: animations are off in Android. Driving state does not matter. */
internal fun surfaceStill(animations: Boolean = animationsOn()): Boolean = !animations

/** The offset (dp) and scale a surface leaves the Home corner with: out from a side rail, or up from a bar. */
internal data class HomePose(val x: Float, val y: Float, val scale: Float)

internal fun homePose(dock: DockPosition?): HomePose {
    val corner = homeCorner(dock)
    return if (dock == DockPosition.START || dock == DockPosition.END) {
        HomePose(22f * corner.horizontalBias, 12f * corner.verticalBias, 0.92f)
    } else {
        HomePose(0f, 30f * corner.verticalBias, 0.94f)
    }
}

/** Goes on to 1 from wherever it is. [still] is there at once, also halfway. */
internal suspend fun Animatable<Float, AnimationVector1D>.settle(still: Boolean, millis: Int) {
    if (still) snapTo(1f) else if (value < 1f) animateTo(1f, tween(millis, easing = SETTLE))
}

/** Runs [progress] to 1. Read the result while drawing, not while composing. */
@Composable
internal fun settled(progress: Animatable<Float, AnimationVector1D>, still: Boolean, millis: Int): () -> Float {
    LaunchedEffect(progress, still) { progress.settle(still, millis) }
    return { if (still) 1f else progress.value }
}

/** Draws a surface [shown] of the way to its place, from [fromAlpha] and, if it [travels], from the Home corner. */
internal fun Modifier.arriving(
    dock: DockPosition?, travels: Boolean, fromAlpha: Float, shown: () -> Float,
): Modifier {
    val corner = homeCorner(dock)
    val pose = homePose(dock)
    return graphicsLayer {
        val left = 1f - shown()
        alpha = 1f - left * (1f - fromAlpha)
        if (travels) {
            transformOrigin = TransformOrigin((corner.horizontalBias + 1f) / 2f, (corner.verticalBias + 1f) / 2f)
            scaleX = 1f - left * (1f - pose.scale)
            scaleY = scaleX
            translationX = left * pose.x.dp.toPx()
            translationY = left * pose.y.dp.toPx()
        }
    }
}

// ------------------------------------------------------------------------------------------------------ sheets

internal enum class SheetArrival(val millis: Int, val fromAlpha: Float, val travels: Boolean) {
    /** Over the bare dashboard. */
    FROM_HOME(220, 0f, true),

    /** In place of another sheet, in the same corner: a change of tone, not a second flight. */
    IN_PLACE(160, 0.6f, false),

    /** Full pages fade in without scaling the grid or moving its hit targets. */
    PAGE(200, 0.5f, false),
}

internal fun sheetArrival(placement: SheetPlacement, replaces: Boolean): SheetArrival = when {
    placement.fillsContent -> SheetArrival.PAGE
    replaces -> SheetArrival.IN_PLACE
    else -> SheetArrival.FROM_HOME
}

/** How dark the scrim is (0 to 1) when it started at [found]: it never lightens between two sheets. */
internal fun dimming(found: Float, shown: Float): Float = found + (1f - found) * shown

/**
 * A sheet as it is drawn now, so that one that takes its place can start from there. One that [returns] comes out of
 * Home and goes back there, moved by [out] alone. In the place of another ([before]) it is out already.
 */
internal class SheetMotion(placement: SheetPlacement, before: SheetMotion?, val returns: Boolean, still: Boolean) {
    private val fromHome = returns && before == null
    private val found = before?.dim() ?: 0f
    val arrival = sheetArrival(placement, replaces = before != null)
    val progress = Animatable(if (still || fromHome) 1f else 0f)

    /** How far the sheet is out of Home. One value for both ways, so either can turn into the other at any point. */
    val out = Animatable(if (still || !fromHome) 1f else 0f)
    val focus = FocusRequester()

    /** What is below the title. */
    val content = FocusRequester()

    /** Whether a control of this sheet has keyboard focus, which it would take with it. */
    var hasFocus = false
    var takesFocus = before?.hasFocus == true

    /** How much of its contents shows while it takes the place of another sheet. */
    fun tone(): Float = arrival.fromAlpha + (1f - arrival.fromAlpha) * progress.value

    fun dim(shown: Float = progress.value): Float =
        dimming(found, shown) * ((out.value - GONE) / (1f - GONE)).coerceIn(0f, 1f)
}

/** [returns]: see [SheetMotion]. */
@Composable
internal fun rememberSheetMotion(placement: SheetPlacement, still: Boolean, returns: Boolean = false): SheetMotion {
    val exit = LocalSheetExit.current
    val motion = remember(exit) {
        Snapshot.withoutReadObservation {
            // Opened again on its way back, a sheet turns round where it is.
            exit?.leaving?.takeIf { returns } ?: SheetMotion(placement, exit?.last, returns && exit != null, still)
        }
    }
    if (exit != null) DisposableEffect(exit, motion) {
        exit.enter(motion)
        onDispose { exit.leave(motion) }
    }
    return motion
}

// ------------------------------------------------------------------------------------------------ back to Home

/** Below this nothing is drawn any more: the last part of a spring is too slow to watch. */
private const val GONE = 0.05f

/**
 * The size of a sheet on its way, as a share of its own. It leaves its place gently and Home at full speed, so it is
 * nearly whole for the first frames of closing and the last ones of opening, when a finger may already be on it.
 */
internal fun sizeOut(out: Float): Float {
    val left = 1f - ((out - GONE) / 0.9f).coerceIn(0f, 1f)
    return 1f - left * left
}

/** How much of the contents shows. They fade into the surface at under half their size, too small to be read. */
internal fun contentsOut(out: Float): Float = ((out - 0.1f) / 0.2f).coerceIn(0f, 1f)

/** How dark (0 to 1) a scrim under another one at [over] has to be for the two together to be as dark as [found]. */
internal fun underScrim(found: Float, over: Float): Float {
    val full = Dash.SCRIM_ALPHA
    return ((1f - (1f - full * found) / (1f - full * over)) / full).coerceIn(0f, 1f)
}

/**
 * The way out of Home for a sheet that opens, and back when it was closed. By then the sheet has left the composition,
 * and with it everything that can be touched, focused or read out: what goes back is its last [picture].
 *
 * Each display's host remembers its own, so the phone and the car picture never move each other. The picture is kept
 * while the sheet is open and for one movement after it, never longer than the host. Main thread only.
 */
@Stable
internal class SheetExit(private val graphics: GraphicsContext, private val scope: CoroutineScope) {
    /** The sheet that is open or was until a moment ago, of any kind: the next one starts from it. */
    var last: SheetMotion? by mutableStateOf(null)
        private set

    /** The same, if it is one that goes back to Home. */
    val sheet: SheetMotion? get() = last?.takeIf { it.returns }
    private var open = false
    private var running: Job? = null
    private var picture: GraphicsLayer? = null

    /** The content area the sheet was last in, its size, and the sheet's place there. */
    private var area: LayoutCoordinates? = null
    private var room = IntSize.Zero
    private var place = IntOffset.Zero

    /** The rail may hide in the very frame the sheet closes in, and the picture still goes to where it was. */
    var rail = RailEdge()
        private set

    /** How dark the scrim was when Control Center took over. */
    var left = 0f
        private set

    /** The open sheet is not on screen, because an app is being carried out of it. */
    var hidden = false

    /** That app was dropped, and it is not known yet whether the sheet closes. It is neither seen nor in reach. */
    var waiting by mutableStateOf(false)
        private set

    /** How far Control Center has come. Read it while drawing. */
    var cover: (() -> Float)? by mutableStateOf(null)

    /** On its way back, or about to be. */
    val leaving: SheetMotion? get() = sheet?.takeUnless { open }

    fun enter(motion: SheetMotion) {
        if (last !== motion) end()
        last = motion
        open = true
        hidden = false
        go { motion.out.animateTo(1f, OUT_OF_HOME) }
    }

    fun leave(motion: SheetMotion) {
        if (last !== motion) return
        open = false
        if (!motion.returns) return
        // Its controls are gone, and the focus with them.
        motion.hasFocus = false
        motion.takesFocus = false
        go { goBack(motion) }
    }

    /** For Control Center in its place: waits until that shows, which can take a moment but not for ever. */
    fun handOver() {
        val motion = leaving ?: return
        left = motion.dim()
        if (motion.out.value >= 0.95f) go {
            withTimeoutOrNull(HANDOVER_MILLIS) { snapshotFlow { cover }.first { it != null } }
            goBack(motion)
        }
    }

    private suspend fun goBack(motion: SheetMotion) {
        motion.out.animateTo(0f, BACK_HOME)
        // Control Center may still be bringing its scrim.
        snapshotFlow { cover?.invoke() ?: 1f }.first { it >= 1f }
        drop()
    }

    /**
     * The app carried out of the sheet was dropped, which closes the sheet unless the change is refused. Only then it
     * comes out of Home again, instead of flashing up over the window that was just placed.
     */
    fun comeBack() {
        val motion = sheet ?: return
        if (animationsOn()) go {
            waiting = true
            motion.out.snapTo(0f)
            delay(REFUSAL_MILLIS)
            waiting = false
            motion.out.animateTo(1f, OUT_OF_HOME)
        }
    }

    /** Cancelling an animation sets its speed to 0, so the next one has to begin, and read it, before that. */
    private fun go(way: suspend CoroutineScope.() -> Unit) {
        val before = running
        running = scope.launch(start = CoroutineStart.UNDISPATCHED, block = way)
        before?.cancel()
    }

    /** Ends the way back here and now. An open sheet stays as it is. */
    fun drop() {
        if (open || last == null) return
        running?.cancel()
        last = null
        waiting = false
        area = null
        picture?.let(graphics::releaseGraphicsLayer)
        picture = null
    }

    /** Another sheet is in its place, or the host is gone. */
    fun end() {
        open = false
        drop()
    }

    /** For the content area a sheet is in. */
    fun marksArea(): Modifier = Modifier.onPlaced { area = it }

    /** For the sheet: draws it on its way by means of its picture, so the last one is there when the sheet is not. */
    fun carries(motion: SheetMotion, rail: RailEdge, color: Color): Modifier = Modifier
        .onPlaced { panel ->
            val all = area?.takeIf { it.isAttached } ?: return@onPlaced
            room = all.size
            place = all.localPositionOf(panel, Offset.Zero).round()
            this.rail = rail
        }
        .drawWithContent {
            // This only records the picture. It has a layer of its own, or every step of the way would record it again.
            drawContent()
            drawOnItsWay(size, color, motion)
        }
        .graphicsLayer {}
        .drawWithContent {
            val layer = picture ?: graphics.createGraphicsLayer().also { picture = it }
            layer.record { this@drawWithContent.drawContent() }
        }

    /** For the host, when the sheet is gone: the same movement with the last picture. */
    fun DrawScope.drawLeft(color: Color, motion: SheetMotion) {
        val whole = picture?.size?.toSize() ?: return
        // Turned or resized meanwhile, the display has no place for it any more.
        if (size.toIntSize() != room) return
        translate(place.x.toFloat(), place.y.toFloat()) { drawOnItsWay(whole, color, motion) }
    }

    /**
     * The whole sheet, smaller, in the Home corner of its place. It is opaque at any size, so nothing can be read through
     * it. Only this drawing moves: the controls are in their place all the time.
     */
    private fun DrawScope.drawOnItsWay(whole: Size, color: Color, motion: SheetMotion) {
        val layer = picture ?: return
        val share = sizeOut(motion.out.value)
        val contents = contentsOut(motion.out.value) * motion.tone()
        if (share == 1f && contents == 1f) return drawLayer(layer)
        if (share == 0f) return
        val rect = grownRect(Size.Zero, whole, share, homeCorner(rail.dock))
        // A page that fills the content has corners only on its way.
        val round = if (whole.toIntSize() == room) ((1f - share) * 8f).coerceAtMost(1f) else 1f
        val radius = minOf(Dash.sheetCorner.toPx() * round, rect.minDimension / 2f)
        clipPath(Path().apply { addRoundRect(RoundRect(rect, CornerRadius(radius))) }) {
            translate(rect.left, rect.top) { scale(share, Offset.Zero) { drawLayer(layer) } }
            drawRect(color, rect.topLeft, rect.size, alpha = 1f - contents)
        }
    }
}

/** Only for a Control Center that never appears. */
private const val HANDOVER_MILLIS = 600L

/** A change that is accepted has closed the sheet by then. */
private const val REFUSAL_MILLIS = 300L

/** Null where every sheet leaves at once: over Settings. */
internal val LocalSheetExit = staticCompositionLocalOf<SheetExit?> { null }

@Composable
internal fun rememberSheetExit(): SheetExit {
    val graphics = LocalGraphicsContext.current
    val scope = rememberCoroutineScope()
    val exit = remember(graphics, scope) { SheetExit(graphics, scope) }
    DisposableEffect(exit) { onDispose(exit::end) }
    return exit
}

/**
 * Whether a closed sheet is drawn on its way back: while no other [sheet] is open and the display [allows] it. A sheet
 * that opens is not dealt with here: Apps is only composed after this, during layout, and goes on from what it finds.
 */
@Composable
internal fun SheetExit.returning(sheet: Sheet?, allows: Boolean, center: Boolean): Boolean {
    val returns = allows && sheet == null && this.sheet != null
    if (!allows || (sheet == null && !returns)) SideEffect(::drop)
    // When Control Center closes again at once, its scrim is gone at once, and this with it.
    if (returns && center) DisposableEffect(this) {
        handOver()
        onDispose(::drop)
    }
    return returns
}

/**
 * The picture of a sheet that was closed, on its way back to Home, and its scrim. Compose it over the dashboard and
 * under everything else, so that whatever opens next is over it. It has no input and no semantics: the next tap goes to
 * what is really there. A display that is locked, covered or going away is not RESUMED, and then nothing stays.
 */
@Composable
internal fun LeavingSheet(exit: SheetExit, sheet: Sheet?, frame: WorkspaceFrame) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val allows = lifecycle == Lifecycle.State.RESUMED && !exit.hidden && !exit.waiting && !surfaceStill()
    val center = frame.workspace.center
    val color = LocalPalette.current.surface.toColor()
    if (!exit.returning(sheet, allows, center)) return
    // A temporary window has a scrim of its own, whole from its first frame.
    val dims = center || !frame.overlay || frame.front != null
    Box(
        Modifier.fillMaxSize().padding(exit.rail.room()).drawBehind {
            val motion = exit.leaving ?: return@drawBehind
            val dim = if (center) underScrim(exit.left, exit.cover?.invoke() ?: 0f) else motion.dim()
            if (dims) drawRect(Color.Black, alpha = Dash.SCRIM_ALPHA * dim)
            with(exit) { drawLeft(color, motion) }
        },
    )
}

/**
 * With a keyboard, focuses the first control inside [focus] after [key] changed what is there, if the pressed control
 * went away with it ([lost]); the next Tab would otherwise start behind the surface. A control that is still there, such
 * as Home on the rail, keeps its focus, and after a touch nothing is focused.
 */
@Composable
internal fun RecoverFocus(focus: FocusRequester, key: Any?, lost: Boolean) {
    val input = LocalInputModeManager.current
    LaunchedEffect(focus, key) {
        if (!lost || input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        // The new controls can take focus once they have been placed.
        withFrameNanos {}
        focus.requestFocus()
    }
}

// -------------------------------------------------------------------------------------------------------- Talk

/** The surface [shown] of the way from size [from] to [to], in the coordinates of [to]. Its [corner] never moves. */
internal fun grownRect(from: Size, to: Size, shown: Float, corner: BiasAbsoluteAlignment): Rect {
    val size = lerp(from, to, shown)
    return Rect(
        Offset(
            (to.width - size.width) * (corner.horizontalBias + 1f) / 2f,
            (to.height - size.height) * (corner.verticalBias + 1f) / 2f,
        ),
        size,
    )
}

/** Not a snapshot state: it is written while drawing and must not draw again. */
internal class DrawnSize(var size: Size = Size.Unspecified)

/** A surface on its way from the size it was [drawn] at when it last changed form. */
internal class SurfaceGrowth(private val from: Size, private val drawn: DrawnSize, val shown: () -> Float) {
    fun rect(to: Size, corner: BiasAbsoluteAlignment): Rect {
        val rect = if (from.isSpecified) grownRect(from, to, shown(), corner) else Rect(Offset.Zero, to)
        drawn.size = rect.size
        return rect
    }
}

/** Starts again from what is on screen, also halfway, whenever [detail] changes. Other changes of size are at once. */
@Composable
internal fun rememberGrowth(detail: Boolean, still: Boolean): SurfaceGrowth {
    val drawn = remember { DrawnSize() }
    val from = remember(detail) { drawn.size }
    val progress = remember(detail) { Animatable(if (still || from.isUnspecified) 1f else 0f) }
    return SurfaceGrowth(from, drawn, settled(progress, still, if (detail) GROW_MILLIS else SHRINK_MILLIS))
}

/**
 * The panel's own background, at its [growth]. The content already has its final size and is cut to the surface; while
 * it shrinks, the part outside the new form is bare [color]: nothing of the old content is ever drawn again.
 */
internal fun Modifier.growingSurface(
    growth: SurfaceGrowth, corner: BiasAbsoluteAlignment, color: Color, outline: Color = Color.Unspecified,
): Modifier = drawWithCache {
    val path = Path()
    val radius = CornerRadius(Dash.sheetCorner.toPx())
    // Half of it is cut off by the clip.
    val stroke = Stroke(4.dp.toPx())
    onDrawWithContent {
        path.rewind()
        path.addRoundRect(RoundRect(growth.rect(size, corner), radius))
        drawPath(path, color)
        clipPath(path) {
            this@onDrawWithContent.drawContent()
            if (outline.isSpecified) drawPath(path, outline, style = stroke)
        }
    }
}
