// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.theme.Dash
import java.util.WeakHashMap

// Where a sheet or Talk sits beside the rail, and how it gets there. Movement is only drawn: a surface has its final
// size and place from the first frame, so every control works at once and no window behind it is measured again. There
// is no movement on the way out: Close, a restriction or a disconnect removes the pixels in the same frame.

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

/** A sheet as it is drawn now, so that one that takes its place can start from there. */
internal class SheetMotion(val arrival: SheetArrival, private val found: Float, val takesFocus: Boolean, still: Boolean) {
    val progress = Animatable(if (still) 1f else 0f)
    val focus = FocusRequester()

    /** What is below the title. */
    val content = FocusRequester()

    /** Whether a control of this sheet has keyboard focus, which it would take with it. */
    var hasFocus = false

    fun dim(shown: Float = progress.value): Float = dimming(found, shown)
}

/** The sheet in each window: the phone's and the car picture's never affect each other. Main thread only. */
private val onScreen = WeakHashMap<View, SheetMotion>()

@Composable
internal fun rememberSheetMotion(placement: SheetPlacement, still: Boolean): SheetMotion {
    val view = LocalView.current
    val motion = remember(view) {
        // While this is composed for the first time, the sheet it replaces is still on screen.
        val before = onScreen[view]
        SheetMotion(
            sheetArrival(placement, replaces = before != null),
            found = Snapshot.withoutReadObservation { before?.dim() } ?: 0f,
            takesFocus = before?.hasFocus == true,
            still,
        )
    }
    DisposableEffect(view, motion) {
        onScreen[view] = motion
        onDispose { if (onScreen[view] === motion) onScreen.remove(view) }
    }
    return motion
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
