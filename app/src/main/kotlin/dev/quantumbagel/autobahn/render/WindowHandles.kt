// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.PaneAction
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.panes.AppPaneContext
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** Only the app actually showing here, not a cover, another display's app or a previous attempt in this slot. */
internal fun AppPaneContext.handleGeneration(pane: PaneModel): Int? {
    val app = pane.kind as? PaneKind.App ?: return null
    if (!liveHere || !modeOn || !interactionAllowed || pane.id in elsewhere) return null
    val slot = slots[pane.id] ?: return null
    if (slot.content.packageName != app.packageName || slot.protected || slot.covered != null) return null
    return slot.generation.takeIf { slot.state == PaneState.VISIBLE || slot.state == PaneState.INTERACTIVE }
}

/**
 * The only area taken from the app. Keep clear of both toolbar corners, the centre of the app and the rail (even
 * when revealed over an immersive app). A stacked window can have a divider grip exactly at its top centre.
 */
internal fun SurfaceModel.handleBounds(pane: PaneModel, target: Dp, unit: Float): RectDp? {
    if (pane.offscreen || pane.id in hidden) return null
    val b = pane.bounds
    val left = maxOf(b.x, content.x)
    val right = minOf(b.right, content.right)
    val top = maxOf(b.y, content.y)
    // No invisible Compose minimum-touch expansion beyond this rectangle. Leave the app's centre tappable.
    val height = 48.0 * unit
    if (minOf(b.bottom, content.bottom) - top < height * 2) return null
    val grip = gripDp(target, unit, editing = false)
    val middle = (left + right) / 2
    val corner = height
    val width = minOf(target.value * unit.toDouble(), right - left - 2 * corner)
    if (width < height) return null
    // Starting a downward drag in the first 24 dp reveals Android's transient bars instead. Keep the
    // handle's centre below that edge on local devices, but never push it into the centre of a short pane.
    val y = if (top == 0.0 && target == Dash.TARGET) minOf(8.0 * unit, b.height / 2 - height) else top
    val centre = RectDp(middle - width / 2, y, width, height)
    // A grip can only be smaller than this square, never larger.
    val blocked = dividers.map { it.bounds.centred(grip, grip) }
    fun clear(r: RectDp) = blocked.none { r.x < it.right && r.right > it.x && r.y < it.bottom && r.bottom > it.y }
    if (clear(centre)) return centre
    return listOf(left + corner, right - corner - height).map { RectDp(it, y, height, height) }.firstOrNull(::clear)
}

/** Siblings of the windows in SolvedBox, below the rail and dividers. Never wrap or resize an app's surface. */
@Composable
internal fun HostedAppHandles(
    model: SurfaceModel,
    apps: AppPaneContext,
    names: Map<PaneId, String>,
    target: Dp,
    unit: Float,
    send: (SurfaceIntent) -> Unit,
    mover: PaneMover?,
    haptics: HapticFeedback?,
) {
    val menu = LocalWindowMenu.current ?: return
    model.panes.forEach { pane ->
        val generation = apps.handleGeneration(pane) ?: return@forEach
        val title = names[pane.id] ?: return@forEach
        val bounds = model.handleBounds(pane, target, unit) ?: return@forEach
        // Discard even a pending single tap if the window changes during the system double-tap interval.
        key(pane.id, generation, model.document.activeScreen, model.document.revision, bounds) {
            val full = model.fullscreen == pane.id
            val toggle = if (full) PaneAction.RESTORE else PaneAction.FULLSCREEN
            WindowHandle(
                bounds, unit, title, full, onMenu = { menu(pane.id) },
                onToggle = { send(SurfaceIntent.PaneControl(pane.id, toggle)) },
                modifier = Modifier.moveWindow(pane.id, bounds, mover, haptics),
            )
        }
    }
}

@Composable
private fun WindowHandle(
    bounds: RectDp, unit: Float, title: String, full: Boolean, onMenu: () -> Unit, onToggle: () -> Unit,
    modifier: Modifier,
) {
    val palette = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val lit = focused || pressed
    val edge = (if (focused) palette.onAccent else palette.control).toColor()
    val name = stringResource(R.string.window_handle, title)
    val toggle = stringResource(if (full) R.string.pane_restore else R.string.pane_fullscreen)
    Box(
        modifier.layoutId(bounds).clip(Dash.control)
            .semantics {
                contentDescription = name
                customActions = listOf(CustomAccessibilityAction(toggle) { onToggle(); true })
            }
            .combinedClickable(
                interactionSource = interaction, indication = LocalIndication.current, role = Role.Button,
                onClickLabel = stringResource(R.string.window_handle_open), onClick = onMenu, onDoubleClick = onToggle,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_more), contentDescription = null,
            tint = (if (lit) palette.onAccent else palette.onSurface).toColor(),
            modifier = Modifier.size((48 * unit).dp, (24 * unit).dp)
                .background((if (lit) palette.accent else palette.surfaceRaised).toColor(), CircleShape)
                .border(if (focused) (3 * unit).dp else unit.dp, edge, CircleShape),
        )
    }
}

/**
 * Visual only: which window this is, whether it is chosen and, by its dots, that it can be dragged. What to do with it is
 * said once, by [EditHint]. EditOverlay keeps its single selection, accessibility and drag target across the whole window.
 */
@Composable
internal fun EditPaneBadge(title: String, selected: Boolean, movable: Boolean) {
    val palette = LocalPalette.current
    val ink = (if (selected) palette.onAccent else palette.onSurface).toColor()
    val fill = (if (selected) palette.accent else palette.surfaceRaised).toColor()
    Row(
        Modifier.clearAndSetSemantics { }.padding(Dash.space2).background(fill, Dash.control)
            .border(1.dp, if (selected) ink else palette.control.toColor(), Dash.control)
            .padding(horizontal = Dash.space3, vertical = Dash.space2),
        horizontalArrangement = Arrangement.spacedBy(Dash.space2), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (movable) Canvas(Modifier.size(16.dp, 24.dp)) {
            for (x in 0..1) for (y in 0..2) {
                drawCircle(ink, 2.dp.toPx(), Offset((4 + 8 * x).dp.toPx(), (4 + 8 * y).dp.toPx()))
            }
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
