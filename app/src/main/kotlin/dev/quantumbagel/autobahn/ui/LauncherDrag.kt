// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box

import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.SolvedLayout
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.render.DashboardImages
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** A drag belongs to a specific document and display. Losing either cancels the source's pointer handler. */
internal class LauncherDrag(
    private val document: ScreenDocument, private val layout: SolvedLayout, private val send: (EditIntent) -> Unit,
) {
    var host: LayoutCoordinates? = null
    var held by mutableStateOf<AppTargets?>(null)
        private set
    var point by mutableStateOf(Offset.Zero)
        private set
    var hover by mutableStateOf<EditIntent?>(null)
        private set

    fun begin(app: LaunchableApp): Boolean {
        if (held != null) return false
        val targets = AppTargets(app, document, layout)
        if (targets.panes.isEmpty() && targets.pin == null) return false
        held = targets
        return true
    }

    fun move(position: Offset, armed: Boolean) {
        point = position
        hover = if (armed) held?.drop(floor(position.x).toInt(), floor(position.y).toInt()) else null
    }

    fun finish(commit: Boolean) {
        val action = hover
        hover = null
        held = null
        if (commit && action != null) send(action)
    }
}

/** Require a deliberate sideways start before allowing free movement to a target, including above/below the icon. */
internal fun startsAppDrag(dx: Float, dy: Float): Boolean = abs(dx) > abs(dy) * 2f

internal fun armsAppDrop(delta: Offset, travel: Float): Boolean =
    abs(delta.x) >= travel && startsAppDrag(delta.x, delta.y)

@Composable
internal fun Modifier.launcherDrag(app: LaunchableApp, drag: LauncherDrag?): Modifier {
    if (drag == null) return this
    var cell by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { cell = it }.pointerInput(app, drag) {
        // Don't replace a window for a small lateral wobble. Returning to the source also cancels a drop.
        val travel = maxOf(48.dp.toPx(), viewConfiguration.touchSlop * 2)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.isConsumed) return@awaitEachGesture
            var claimed = false
            var armed = false
            var commit = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (!claimed) {
                        if (!change.pressed || change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        if (delta.getDistance() < viewConfiguration.touchSlop) continue
                        // Don't claim the first few pixels of a curved vertical scroll or take over after the grid did.
                        if (!startsAppDrag(delta.x, delta.y) || abs(delta.y) >= viewConfiguration.touchSlop) break
                        if (abs(delta.x) < travel / 2) continue
                        if (!drag.begin(app)) break
                        claimed = true
                    }
                    val source = cell?.takeIf { it.isAttached } ?: break
                    val host = drag.host?.takeIf { it.isAttached } ?: break
                    change.consume()
                    if (!armed && change.pressed) armed = armsAppDrop(delta, travel)
                    val previous = drag.hover
                    drag.move(host.localPositionOf(source, change.position), armed && delta.getDistance() >= travel)
                    if (!change.pressed) {
                        // A last-moment change on finger-up was never highlighted. Don't silently choose that target.
                        commit = previous != null && previous == drag.hover
                        break
                    }
                }
            } finally {
                if (claimed) drag.finish(commit)
            }
        }
    }
}

@Composable
internal fun DragBadge(drag: LauncherDrag, targets: AppTargets, images: DashboardImages) {
    val palette = LocalPalette.current
    val hint = when {
        drag.hover is EditIntent.Pin || targets.panes.isEmpty() -> R.string.place_drag_pin
        targets.railFull -> R.string.app_drag_rail_full
        targets.pin == null -> R.string.place_drag_window
        else -> R.string.place_drag_both
    }
    Box(Modifier.fillMaxSize().padding(LocalRailEdge.current.room()).padding(Dash.space3), contentAlignment = Alignment.TopCenter) {
        Text(
            stringResource(hint, targets.app.label),
            Modifier.clip(Dash.control).background(palette.surface.toColor()).padding(Dash.space4),
            color = palette.onSurface.toColor(), style = MaterialTheme.typography.titleMedium,
        )
    }
    Box(
        Modifier.absoluteOffset {
            IntOffset(drag.point.x.roundToInt() - 28.dp.roundToPx(), (drag.point.y.roundToInt() - 80.dp.roundToPx()).coerceAtLeast(0))
        }.clip(Dash.control).background(palette.surfaceRaised.toColor()).padding(Dash.space1),
    ) { AppIcon(targets.app.packageName, targets.app.label, images, 48.dp) }
}
