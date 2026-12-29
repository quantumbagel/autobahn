// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.PaneAction
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.RecoverFocus
import kotlin.math.abs

/**
 * A divider's grip: drag it, tap it for step buttons, tap it twice to make both sides equal. With the keyboard, arrows
 * move it (Shift for one point) and Home and End go to the limits; accessibility services get the same as a slider.
 * [unit] is the profile dp in one host dp, so a scaled preset's grip is not smaller to the finger.
 */
@Composable
internal fun DividerGrip(
    divider: DividerModel,
    rect: RectDp,
    control: DividerControl,
    projected: (() -> RectDp)?,
    gestures: ArrangeGestures,
    description: String,
    unit: Float,
    editing: Boolean,
    open: Boolean,
    haptics: HapticFeedback?,
    onBegin: () -> Unit,
    onOpen: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    val row = divider.axis == Axis.ROW
    val active = gestures.active == divider.ref
    val current by rememberUpdatedState(control)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var pressed by remember(gestures) { mutableStateOf(false) }
    var lastTap by remember { mutableLongStateOf(0L) }
    val twice = LocalViewConfiguration.current.doubleTapTimeoutMillis
    val tap by rememberUpdatedState {
        val now = SystemClock.uptimeMillis()
        val second = now - lastTap < twice
        lastTap = if (second) 0L else now
        // The first tap already answered, so nothing waits to see whether there is a second.
        if (second) control.balance() else onOpen(!open)
    }
    val begin by rememberUpdatedState(onBegin)

    val less = stringResource(if (row) R.string.divider_move_start else R.string.divider_move_up)
    val more = stringResource(if (row) R.string.divider_move_end else R.string.divider_move_down)
    val balance = stringResource(R.string.arrange_balance)
    val buttons = stringResource(if (open) R.string.arrange_divider_close else R.string.arrange_divider_buttons)
    val shown = DividerMove(control.span, control.span.firstDp)
    val ratio = ratioSides(shown.percent, divider.axis)

    val lit = editing || open || pressed || focused || active
    val bar by animateColorAsState((if (lit) palette.accent else palette.onSurfaceMuted).toColor(), tween(80), label = "grip")
    Box(
        Modifier
            .layoutId(rect)
            .graphicsLayer {
                val b = projected?.invoke() ?: divider.bounds
                translationX = ((b.x + b.width / 2 - divider.bounds.x - divider.bounds.width / 2) * density).toFloat()
                translationY = ((b.y + b.height / 2 - divider.bounds.y - divider.bounds.height / 2) * density).toFloat()
            }
            .semantics {
                contentDescription = description
                stateDescription = ratio
                val span = control.span
                progressBarRangeInfo = ProgressBarRangeInfo(
                    (shown.firstDp / span.pairDp).toFloat(),
                    (span.minDp / span.pairDp).toFloat()..(span.maxDp / span.pairDp).toFloat(),
                )
                setProgress { control.toShare(it.toDouble()); true }
                onClick(buttons) { tap(); true }
                customActions = listOf(
                    CustomAccessibilityAction(less) { control.step(-STEP); true },
                    CustomAccessibilityAction(more) { control.step(STEP); true },
                    CustomAccessibilityAction(balance) { control.balance(); true },
                )
            }
            .onKeyEvent { event ->
                // A held Enter repeats faster than a double tap: only its first event counts.
                val press = pressOf(event.key, event.type, event.nativeKeyEvent.repeatCount)
                if (press == true) tap()
                if (press != null) return@onKeyEvent true
                val points = if (event.isShiftPressed) 1 else STEP
                val action: (() -> Unit)? = when (event.key) {
                    if (row) Key.DirectionLeft else Key.DirectionUp -> ({ control.step(-points) })
                    if (row) Key.DirectionRight else Key.DirectionDown -> ({ control.step(points) })
                    Key.MoveHome -> ({ control.toLimit(first = true) })
                    Key.MoveEnd -> ({ control.toLimit(first = false) })
                    else -> null
                }
                if (action != null && event.type == KeyEventType.KeyDown) action()
                action != null
            }
            .keyboardFocusable(interaction)
            .pointerInput(gestures, divider.ref, row) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    val catching = gestures.flight != null
                    if (!current.begin()) return@awaitEachGesture
                    first.consume()
                    pressed = true
                    val samples = ArrayDeque<Pair<Long, Float>>()
                    samples.add(first.uptimeMillis to 0f)
                    var moved = Offset.Zero
                    var dragging = catching
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == first.id } ?: break
                            if (change.isConsumed) break
                            // Compose maps both ends of the delta through the *current* layer. Track a
                            // stationary coordinate, not the pointer's position inside the moving grip.
                            moved += change.positionChange()
                            change.consume()
                            val along = if (row) moved.x else moved.y
                            // Keep a short baseline even with batched MOVE events or an UP at the
                            // last MOVE's timestamp. A pause before lifting spends the velocity.
                            val time = change.uptimeMillis
                            while (samples.size > 1 && time - samples[1].first >= 60) samples.removeFirst()
                            samples.add(time to along)
                            if (!dragging && abs(along) > viewConfiguration.touchSlop) {
                                dragging = true
                                begin()
                                lastTap = 0L
                            }
                            current.drag((along / density).toDouble())
                            if (!change.pressed) {
                                if (dragging) {
                                    val (whenMs, start) = samples.first()
                                    val elapsed = time - whenMs
                                    val speed = if (elapsed in 1..120) (along - start) * 1000.0 / elapsed / density else 0.0
                                    current.release(speed, System.nanoTime())
                                    haptics?.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                } else {
                                    current.cancel()
                                    tap()
                                }
                                break
                            }
                        }
                    } finally {
                        pressed = false
                        current.cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // The bar fits the gap; a ring in the field's colour keeps it apart from any window or app beside it.
        val thick = (5 * unit).dp
        val long = (48 * unit).dp
        val ring = (4 * unit).dp
        Box(
            Modifier
                .background(if (focused) palette.onSurface.toColor() else palette.background.toColor(), CircleShape)
                .padding(ring)
                .size(if (row) thick else long, if (row) long else thick)
                .background(bar, CircleShape),
        )
    }
}

@Composable
private fun ratioSides(percent: Int, axis: Axis): String = stringResource(
    if (axis == Axis.ROW) R.string.arrange_ratio_sides else R.string.arrange_ratio_stacked, percent, 100 - percent,
)

/** Both sides' shares, shown only while they change or can be stepped. */
@Composable
private fun Ratio(percent: Int, axis: Axis, modifier: Modifier) {
    val spoken = ratioSides(percent, axis)
    Text(
        stringResource(R.string.arrange_ratio, percent, 100 - percent),
        // Only digits: without a direction of its own a right-to-left language would put the right side's share first.
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr),
        color = LocalPalette.current.onSurface.toColor(),
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
    )
}

/** What floats over the windows at host size. */
@Composable
private fun Modifier.floating(accent: Boolean = false): Modifier {
    val palette = LocalPalette.current
    val edge = if (accent) Modifier.border(2.dp, palette.accent.toColor(), Dash.control)
    else Modifier.border(1.dp, palette.outline.toColor(), Dash.control)
    return clip(Dash.control).background(palette.surfaceRaised.toColor()).then(edge)
}

/** The shares beside a divider being dragged. */
@Composable
internal fun DividerRatio(percent: Int, axis: Axis, limit: Boolean, modifier: Modifier) {
    Box(modifier.floating(accent = limit), contentAlignment = Alignment.Center) {
        Ratio(percent, axis, Modifier)
    }
}

internal val RATIO_WIDTH = 104.dp
internal val RATIO_HEIGHT = 48.dp

internal fun stepsWidth(target: Dp): Dp = target * 3 + RATIO_WIDTH

/** The tapped divider without dragging: five points either way, or both sides equal. */
@Composable
internal fun DividerSteps(move: DividerMove, axis: Axis, control: DividerControl, target: Dp, modifier: Modifier) {
    val row = axis == Axis.ROW
    val focus = remember { FocusRequester() }
    FocusSurface(focus)
    // Left and right here are the display's, like the divider's own: in a right-to-left language too.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier.floating().focusRequester(focus).focusGroup().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(
                R.drawable.ic_chevron_right, stringResource(if (row) R.string.divider_move_start else R.string.divider_move_up),
                target, turn = if (row) 180f else 270f, enabled = !move.atMin,
            ) { control.step(-STEP) }
            Ratio(move.percent, axis, Modifier.width(RATIO_WIDTH))
            StepButton(
                R.drawable.ic_chevron_right, stringResource(if (row) R.string.divider_move_end else R.string.divider_move_down),
                target, turn = if (row) 0f else 90f, enabled = !move.atMax,
            ) { control.step(STEP) }
            val balanced = DividerMove(move.span, move.span.balancedDp)
            StepButton(
                R.drawable.ic_pane_balance, stringResource(R.string.arrange_balance),
                target, turn = if (row) 0f else 90f, enabled = abs(balanced.firstDp - move.firstDp) >= 0.5,
            ) { control.balance() }
        }
    }
}

@Composable
private fun StepButton(
    @DrawableRes icon: Int, description: String, size: Dp, turn: Float, enabled: Boolean, onClick: () -> Unit,
) {
    val ink = LocalPalette.current.onSurface.toColor()
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.size(size).clip(Dash.control).focusRing(interaction, ink, Dash.control)
            .clickable(interaction, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon), contentDescription = null,
            tint = if (enabled) ink else ink.copy(alpha = 0.38f), modifier = Modifier.size(28.dp).rotate(turn),
        )
    }
}

/**
 * What to do now, once for the whole dashboard: choosing a window, or the other one of a swap. Nothing once a window is
 * chosen, because its menu says the rest.
 */
@StringRes
internal fun editHint(swapping: Boolean, selected: Boolean, movable: Boolean): Int? = when {
    swapping -> R.string.edit_hint_swap
    selected -> null
    movable -> R.string.edit_hint_arrange
    else -> R.string.edit_hint_choose
}

/** The one line of help while editing, under [display] when another display than this one is edited. It takes no touch. */
@Composable
internal fun EditHint(display: String?, hint: String?, modifier: Modifier) {
    if (display == null && hint == null) return
    val ink = LocalPalette.current.onSurface.toColor()
    Column(
        modifier.floating().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (display != null) Text(
            display, style = MaterialTheme.typography.titleMedium, color = ink, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (hint != null) Text(
            hint, style = MaterialTheme.typography.bodyLarge, color = ink, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The selected window's actions: one row, and under it, when [expanded], what else a drag can do. Swap leads to the other
 * windows themselves, so they are not listed again. Closing is last, away from the actions used most; the [only] window
 * shown stays, without its content. [focus] is the row, for a window that was selected with the keyboard.
 */
@Composable
internal fun WindowActions(
    pane: PaneId,
    title: String,
    fullscreen: Boolean,
    only: Boolean,
    choices: WindowChoices,
    names: Map<PaneId, String>,
    target: Dp,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    focus: FocusRequester,
    send: (SurfaceIntent) -> Unit,
    modifier: Modifier,
) {
    val palette = LocalPalette.current

    // The row that was pressed goes away with the menu; the keyboard goes on from the button that opened it.
    val more = remember { FocusRequester() }
    val rows = remember { RowsFocus() }
    RecoverFocus(more, expanded, lost = remember(expanded) { !expanded && rows.focused })
    FocusSurface(focus)

    @Composable
    fun quick(
        @DrawableRes icon: Int, description: Int, label: Int, modifier: Modifier = Modifier, onClick: () -> Unit,
    ) = ControlButton(
        icon, stringResource(description), Dash.CAR_TARGET, modifier,
        label = stringResource(label), onClick = onClick,
    )
    fun act(intent: SurfaceIntent) {
        onExpand(false)
        send(intent)
    }
    Column(
        modifier.floating(accent = true).semantics { paneTitle = title }.focusRequester(focus).focusGroup(),
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            quick(R.drawable.ic_replace, R.string.pane_replace, R.string.pane_replace_short) {
                act(SurfaceIntent.PaneControl(pane, PaneAction.REPLACE))
            }
            if (choices.swaps.isNotEmpty()) {
                quick(R.drawable.ic_swap, R.string.pane_swap, R.string.pane_swap_short) {
                    act(SurfaceIntent.PaneControl(pane, PaneAction.SWAP))
                }
            }
            if (fullscreen) {
                quick(R.drawable.ic_fullscreen_exit, R.string.pane_restore, R.string.pane_restore) {
                    act(SurfaceIntent.PaneControl(pane, PaneAction.RESTORE))
                }
            } else {
                quick(R.drawable.ic_fullscreen, R.string.pane_fullscreen, R.string.pane_fullscreen) {
                    act(SurfaceIntent.PaneControl(pane, PaneAction.FULLSCREEN))
                }
            }
            // One button that changes its name: two would drop the keyboard's focus with every press.
            quick(
                R.drawable.ic_more, if (expanded) R.string.arrange_less else R.string.arrange_more,
                if (expanded) R.string.arrange_less_short else R.string.arrange_more_short,
                Modifier.focusRequester(more).semantics {
                    if (expanded) collapse { onExpand(false); true } else expand { onExpand(true); true }
                },
            ) { onExpand(!expanded) }
        }
        if (!expanded) return@Column
        HorizontalDivider(color = palette.outline.toColor())
        Column(Modifier.onFocusChanged { rows.focused = it.hasFocus }.verticalScroll(rememberScrollState())) {
            // The expanded menu can cover the selected window's name. Its title scrolls with the rows on short displays.
            Box(
                Modifier.fillMaxWidth().heightIn(min = MENU_TITLE_HEIGHT).padding(horizontal = Dash.space4),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    title, style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics { },
                )
            }
            if (choices.settings) {
                MenuRow(R.drawable.ic_settings, stringResource(R.string.tile_settings), target) {
                    act(SurfaceIntent.PaneControl(pane, PaneAction.SETTINGS))
                }
            }
            choices.docks.forEach { edge ->
                MenuRow(R.drawable.ic_pane_dock, dockLabel(edge), target, turn = dockTurn(edge)) {
                    act(EditIntent.DockPane(pane, edge))
                }
            }
            if (choices.minimize) {
                MenuRow(R.drawable.ic_pane_minimize, stringResource(R.string.arrange_minimize), target) {
                    act(EditIntent.MinimizePane(pane))
                }
            }
            choices.restore.forEach { hidden ->
                MenuRow(R.drawable.ic_window, stringResource(R.string.arrange_restore, names[hidden].orEmpty()), target) {
                    act(EditIntent.RestorePane(hidden))
                }
            }
            MenuRow(R.drawable.ic_close, stringResource(if (only) R.string.window_leave_empty else R.string.pane_close), target) {
                act(SurfaceIntent.PaneControl(pane, PaneAction.CLOSE))
            }
        }
    }
}

/** Not a snapshot state: only read when the rows go away, before they do. */
private class RowsFocus(var focused: Boolean = false)

internal val WindowChoices.quickCount: Int get() = if (swaps.isEmpty()) 3 else 4

/** The rows [WindowActions] adds when expanded, to place it before it is measured. */
internal val WindowChoices.rows: Int
    get() = docks.size + listOf(settings, minimize).count { it } + restore.size + 1

private val MENU_TITLE_HEIGHT = 40.dp

internal fun WindowChoices.menuHeight(target: Dp): Dp = 1.dp + MENU_TITLE_HEIGHT + target * rows

@Composable
private fun MenuRow(@DrawableRes icon: Int, label: String, target: Dp, turn: Float = 0f, onClick: () -> Unit) {
    val ink = LocalPalette.current.onSurface.toColor()
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = target).focusRing(interaction, ink, Dash.control)
            .clickable(interaction, LocalIndication.current, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(26.dp).rotate(turn))
        Text(
            label, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun dockLabel(edge: Side): String = stringResource(
    when (edge) {
        Side.START -> R.string.arrange_dock_left
        Side.END -> R.string.arrange_dock_right
        Side.TOP -> R.string.arrange_dock_top
        Side.BOTTOM -> R.string.arrange_dock_bottom
    },
)

private fun dockTurn(edge: Side): Float = when (edge) {
    Side.START -> 0f
    Side.TOP -> 90f
    Side.END -> 180f
    Side.BOTTOM -> 270f
}

/** The picture in [DropPreview], as large as fits its box without changing the windows' proportions. */
internal fun miniature(content: RectDp): Pair<Dp, Dp> {
    val scale = minOf(176 / content.width, 120 / content.height)
    return (content.width * scale).toFloat().dp to (content.height * scale).toFloat().dp
}

internal val DROP_WIDTH = 208.dp

internal fun dropHeight(content: RectDp): Dp = miniature(content).second + 52.dp

/** Under the finger while a window is dragged: the layout letting go would give, and that in words. */
@Composable
internal fun DropPreview(drag: PaneDrag, model: SurfaceModel, names: Map<PaneId, String>, modifier: Modifier) {
    val palette = LocalPalette.current
    val drop = drag.drop
    val works = drop != null && !drag.refused
    val shown = drag.landing?.takeIf { works } ?: model
    val words = when {
        drag.refused -> stringResource(R.string.arrange_drop_refused)
        drop is Drop.Swap -> stringResource(R.string.arrange_swap_with, names[drop.other].orEmpty())
        drop is Drop.Dock -> dockLabel(drop.edge)
        else -> stringResource(R.string.arrange_drop_cancel)
    }
    Column(
        modifier.floating(accent = works).padding(Dash.space2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        val (width, height) = miniature(shown.content)
        val field = palette.background.toColor()
        val window = palette.onSurfaceMuted.toColor().copy(alpha = 0.45f)
        val moved = if (works) palette.accent.toColor() else palette.onSurfaceMuted.toColor()
        Canvas(Modifier.size(width, height).background(field, RoundedCornerShape(4.dp))) {
            val k = size.width / shown.content.width.toFloat()
            shown.panes.forEach { p ->
                drawRoundRect(
                    if (p.id == drag.pane) moved else window,
                    Offset((p.bounds.x - shown.content.x).toFloat() * k, (p.bounds.y - shown.content.y).toFloat() * k),
                    Size(p.bounds.width.toFloat() * k, p.bounds.height.toFloat() * k),
                    CornerRadius(3.dp.toPx()),
                )
            }
        }
        Text(
            words, style = MaterialTheme.typography.labelLarge, color = palette.onSurface.toColor(),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Where the dragged window would land, drawn over the windows that are still in their places. */
@Composable
internal fun Landing(bounds: RectDp) {
    val accent = LocalPalette.current.accent.toColor()
    val shape = RoundedCornerShape(Dash.windowCorner)
    Box(Modifier.layoutId(bounds).background(accent.copy(alpha = 0.18f), shape).border(4.dp, accent, shape))
}


/** Percentage points of one step. */
private const val STEP = 5
