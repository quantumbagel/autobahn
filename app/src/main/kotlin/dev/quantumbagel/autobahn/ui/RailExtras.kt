// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.clock.ClockReading
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.render.keyboardPress
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.flow.StateFlow

/** One fixed target. A preview or a host without a workspace must not install an alerts handler. */
@Composable
internal fun RailStatusButton(bounds: RectDp, clock: StateFlow<ClockReading>?, frame: WorkspaceFrame?, enabled: Boolean) {
    val reading = clock?.collectAsStateWithLifecycle()?.value
    val count = frame?.unread ?: 0
    val alerts = if (count > 0) stringResource(R.string.workspace_unread, count) else stringResource(R.string.workspace_alerts)
    val label = if (reading == null) alerts else stringResource(
        R.string.rail_home_time_status, listOfNotNull(reading.time, reading.dayPeriod).joinToString(" "), alerts,
    )
    val button = if (frame == null) Modifier else Modifier
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.rail_home_notifications), onClick = frame::alerts)
        .semantics { contentDescription = label }
    Box(Modifier.layoutId(bounds).clipToBounds().then(button), contentAlignment = Alignment.Center) {
        RailStatusMark(reading?.time, count)
    }
}

/** Keep the bell and badge on their own line so they never cover the digits, even on a 64 dp bar slot. */
@Composable
internal fun RailStatusMark(time: String?, count: Int = 0, iconSize: Dp = 22.dp) {
    val palette = LocalPalette.current
    val ink = palette.onRail.toColor()
    Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_alerts), null, Modifier.size(iconSize), ink)
            if (count > 0) {
                Box(
                    Modifier.padding(start = 2.dp).size(if (count < 10) 22.dp else 32.dp, 22.dp)
                        .background(palette.accent.toColor(), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        if (count > 99) stringResource(R.string.rail_home_badge_max) else count.toString(),
                        style = TextStyle(color = palette.onAccent.toColor(), fontWeight = FontWeight.Bold),
                        autoSize = TextAutoSize.StepBased(8.sp, 14.sp), maxLines = 1,
                    )
                }
            }
        }
        if (time != null) {
            BasicText(
                time, Modifier.padding(horizontal = 3.dp), maxLines = 1,
                style = TextStyle(color = ink, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                autoSize = TextAutoSize.StepBased(10.sp, 22.sp),
            )
        }
    }
}

/** Keep the rest of the edge available to the hosted app. A tap is an accessible alternative to the swipe. */
@Composable
internal fun BoxScope.RailReveal(dock: DockPosition, reveal: () -> Unit) {
    val vertical = dock == DockPosition.START || dock == DockPosition.END
    val side = when (dock) {
        DockPosition.START -> AbsoluteAlignment.CenterLeft
        DockPosition.END -> AbsoluteAlignment.CenterRight
        DockPosition.TOP -> Alignment.TopCenter
        DockPosition.BOTTOM -> Alignment.BottomCenter
    }
    val label = stringResource(R.string.workspace_reveal)
    Box(
        Modifier.align(side).size(if (vertical) 32.dp else 128.dp, if (vertical) 128.dp else 32.dp)
            // Reserve only this short strip; Android Back remains available on the rest of the edge.
            .systemGestureExclusion()
            .keyboardPress(Dash.panel, reveal)
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick(label) { reveal(); true }
            }
            .pointerInput(dock) {
                // Claim the initial contact, before an embedded AndroidView or system edge gesture can win.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                    reveal()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val palette = LocalPalette.current
        Box(Modifier.background(palette.surfaceRaised.toColor(), Dash.panel).padding(5.dp)) {
            Box(Modifier.size(if (vertical) 4.dp else 44.dp, if (vertical) 44.dp else 4.dp)
                .background(palette.onSurface.toColor(), Dash.control))
        }
    }
}
