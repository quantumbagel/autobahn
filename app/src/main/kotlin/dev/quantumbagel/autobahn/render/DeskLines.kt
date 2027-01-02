// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import dev.quantumbagel.autobahn.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Line
import dev.quantumbagel.autobahn.core.arrange.Rest
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.abs

/** Where [line] is now: in the gap its windows leave, also while they move. Null when they are gone. */
internal fun Desk.gapOf(line: Line): RectDp? {
    val held = run?.takeIf { it.line.ref == line.ref }
    if (line.ref == null) {
        val at = held?.at?.value ?: 0.0
        val b = line.bounds
        return if (line.axis == Axis.ROW) b.copy(x = b.x + if (b.x > 200) -at else at) else b.copy(y = b.y + if (b.y > 200) -at else at)
    }
    val row = line.axis == Axis.ROW
    val before = line.before.mapNotNull(::pose)
    val after = line.after.mapNotNull(::pose)
    if (before.isEmpty() || after.isEmpty()) return null
    val from = if (row) before.maxOf { it.right } else before.maxOf { it.bottom }
    val to = if (row) after.minOf { it.x } else after.minOf { it.y }
    val gap = if (row) line.bounds.width else line.bounds.height
    val at = (from + to - gap) / 2
    // A perpendicular drag changes both ends, even if the gap itself hasn't moved along its axis.
    fun start(r: RectDp) = if (row) r.y else r.x
    fun end(r: RectDp) = if (row) r.bottom else r.right
    val first = maxOf(before.minOf(::start), after.minOf(::start))
    val last = minOf(before.maxOf(::end), after.maxOf(::end))
    val length = (last - first).coerceAtLeast(0.0)
    return if (row) RectDp(at, first, gap, length) else RectDp(first, at, length, gap)
}

/**
 * A line between windows. The target is [target] wide at the mark only; along the rest of the gap a finger takes a few dp of each
 * window. It follows the finger, can be thrown, caught and turned round, and a tap is [onTap].
 */
@Composable
internal fun DeskLine(
    line: Line,
    rules: Arranger,
    standing: Standing,
    desk: Desk,
    target: Dp,
    label: String,
    enabled: Boolean,
    haptics: HapticFeedback?,
    onRest: (LineRun, Rest) -> Unit,
    onTap: () -> Unit,
    /** The windows are being arranged, so all of it can be seen. */
    arranging: Boolean = false,
    /** What a screen reader says of where it stands. */
    state: String? = null,
    nextSize: (() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val resize = stringResource(R.string.desk_size)
    val row = line.axis == Axis.ROW
    val inwards = remember(rules) { rules.room.edge.axis == line.axis && !rules.room.edge.before }
    val now by rememberUpdatedState(Triple(rules, standing, line))
    val rest by rememberUpdatedState(onRest)
    val tap by rememberUpdatedState(onTap)
    var pressed by remember { mutableStateOf(false) }
    val held = desk.run?.line?.ref == line.ref && desk.run?.held == true
    val others = desk.run != null && !held
    val hot by animateFloatAsState(if (held || pressed || arranging) 1f else 0f, tween(120), label = "line")
    val shown by animateFloatAsState(if (!enabled) 0f else if (others) 0.35f else if (line.main) 1f else 0.8f, tween(120), label = "others")
    val b = line.bounds
    // Only the central grip needs the full target. Keep the rest of the divider clear for app gestures.
    val wide = if (line.ref == null) target.value.toDouble() else maxOf(target, Dash.CAR_TARGET).value.toDouble()
    val centre = b.x + b.width / 2 to b.y + b.height / 2
    val grip = RectDp(centre.first - wide / 2, centre.second - wide / 2, wide, wide)
    val slit = if (row) RectDp(centre.first - SLIT / 2, b.y + CLEAR, SLIT, (b.height - 2 * CLEAR).coerceAtLeast(0.0))
    else RectDp(b.x + CLEAR, centre.second - SLIT / 2, (b.width - 2 * CLEAR).coerceAtLeast(0.0), SLIT)
    val live by remember(desk, line) { derivedStateOf { desk.gapOf(line) ?: b } }
    // Translate both targets by their centres. Stretch only the invisible strip, keeping the grip circular.
    fun moved(strip: Boolean) = Modifier.graphicsLayer {
        val g = live
        translationX = ((g.x + g.width / 2 - centre.first) * density).toFloat()
        translationY = ((g.y + g.height / 2 - centre.second) * density).toFloat()
        if (strip) {
            val length = (if (row) g.height else g.width) - 2 * CLEAR
            val base = if (row) slit.height else slit.width
            val scale = if (base > 0) (length.coerceAtLeast(0.0) / base).toFloat() else 1f
            if (row) scaleY = scale else scaleX = scale
        }
    }
    val hand = Modifier.pointerInput(enabled, row, inwards) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val first = awaitFirstDown()
            first.consume()
            pressed = true
            val pace = Pace()
            var by = Offset.Zero
            pace.add(first.uptimeMillis, 0f, 0f)
            val (rules, standing, line) = now
            // Caught on its way, it is held from the first moment. At rest it waits for the finger to mean it.
            var run = if (desk.run != null) desk.grab(rules, standing, line) else null
            val sign = if (inwards) -1 else 1
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                    if (change.cancelled) break
                    // Both ends of a movement are measured in the moving line, so it is summed.
                    by += change.positionChange()
                    change.consume()
                    pace.add(change.uptimeMillis, by.x, by.y)
                    val along = if (row) by.x else by.y
                    if (run == null && abs(along) > viewConfiguration.touchSlop) run = desk.grab(rules, standing, line)
                    if (run != null && desk.drag((along / density).toDouble() * sign)) {
                        haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                    if (!change.pressed) {
                        val speed = pace.at(change.uptimeMillis).let { if (row) it.first else it.second } / density * sign
                        val going = run
                        if (going == null) tap() else desk.release(speed)?.let { rest(going, it) }
                        run = null
                        break
                    }
                }
            } finally {
                pressed = false
                if (run != null) desk.cancel()
            }
        }
    }
    Box(Modifier.layoutId(slit).then(moved(strip = true)).then(hand))
    val control = if (!enabled) Modifier else Modifier.semantics {
        contentDescription = label
        state?.let { stateDescription = it }
        role = Role.Button
        onClick { tap(); true }
        if (nextSize != null) customActions = listOf(CustomAccessibilityAction(resize) { nextSize(); true })
    }.then(if (nextSize != null) Modifier.keyboardPress(RoundedCornerShape(12.dp), onHold = nextSize, onPress = tap)
        else Modifier.keyboardPress(RoundedCornerShape(12.dp), tap))
    Box(
        Modifier.layoutId(grip).then(moved(strip = false)).then(hand).then(control)
            .drawBehind {
                if (shown <= 0.01f) return@drawBehind
                val long = if (row) live.height else live.width
                val rested = if (line.main) 56.0 else 32.0
                val length = (rested + (maxOf(56.0, long - 32) - rested) * hot * (if (held || arranging) 1f else 0.4f)).coerceAtMost(long).toFloat() * density
                val thick = (if (line.main || hot > 0.5f) 4f else 3f) * density
                val size = if (row) Size(thick, length) else Size(length, thick)
                drawRoundRect(
                    lerp(palette.control.toColor(), palette.onSurface.toColor(), hot),
                    Offset((this.size.width - size.width) / 2, (this.size.height - size.height) / 2), size, CornerRadius(2.dp.toPx()),
                    alpha = shown,
                )
            },
    )
}

/** How far a finger beside the mark may be from the gap's middle, on both sides together. */
private const val SLIT = 16.0
private const val CLEAR = 6.0
