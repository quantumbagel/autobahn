// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.phoneCalls
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.RanLine
import dev.quantumbagel.autobahn.home.RanPress
import dev.quantumbagel.autobahn.home.RanState
import dev.quantumbagel.autobahn.render.AppFace
import dev.quantumbagel.autobahn.settings.ActionChoice
import dev.quantumbagel.autobahn.settings.TriggerChoice
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LARGE_TEXT_FROM
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay

/**
 * What an automation just did, for a few seconds: at the foot of the windows beside the edge, which goes on saying the next turn
 * and what plays. A call, Talk, a question and the notifications have the display to themselves.
 *
 * Compose it right after the desk. The knob comes to its button after the edge, and it never takes the focus: a press that is
 * already on its way would undo something.
 */
@Composable
internal fun RanCard(container: AppContainer, ui: HomeUiState, workspace: Workspace, talking: Boolean) {
    val line = ui.ran ?: return
    // A call or a panel can cover the same result briefly. Its entrance belongs to the run.
    val there = remember(line.id) { Animatable(if (surfaceStill()) 1f else 0f) }
    LaunchedEffect(there) { there.animateTo(1f, tween(180)) }
    val ringing by phoneCalls.ringing.collectAsState()
    if (talking || ringing != null || ui.sheetFor(workspace.car) != null || workspace.center || workspace.bannerDetail) return
    LifecycleResumeEffect(line) {
        container.assistant.onRanVisible(line.id, true)
        onPauseOrDispose { container.assistant.onRanVisible(line.id, false) }
    }
    val edge = LocalRailEdge.current
    val reading by container.spokenMessages.reader.state.collectAsState()
    key(line.id) {
        // A message that is read aloud has its Stop at the foot.
        val above = remember { reading != null }
        BoxWithConstraints(Modifier.fillMaxSize().padding(edge.room()).padding(Dash.space2)) {
            val at = when (edge.dock) {
                DockPosition.END -> if (above) AbsoluteAlignment.TopRight else AbsoluteAlignment.BottomRight
                DockPosition.START -> if (above) AbsoluteAlignment.TopLeft else AbsoluteAlignment.BottomLeft
                DockPosition.BOTTOM, null -> if (above) Alignment.TopCenter else Alignment.BottomCenter
            }
            val narrow = maxWidth < SIDE_BY_SIDE || LocalDensity.current.fontScale >= LARGE_TEXT_FROM
            val position = Modifier.align(at).graphicsLayer {
                alpha = there.value
                translationY = (1f - there.value) * 24.dp.toPx()
            }
            Card(container, line, line.pressAt(ui.document?.revision), narrow, position) { container.assistant.onRanPress(line.id, it) }
        }
    }
}

@Composable
private fun Card(container: AppContainer, line: RanLine, press: RanPress?, narrow: Boolean, modifier: Modifier, onPress: (RanPress) -> Unit) {
    val p = LocalPalette.current
    // Turning to the button takes longer than reaching for it.
    val byKnob = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    if (byKnob && press != null) LaunchedEffect(line.state) {
        delay(KNOB_MS)
        onPress(RanPress.HOLD)
    }
    val button: @Composable (Modifier) -> Unit = { at ->
        if (press != null) SecondaryButton(
            stringResource(if (press == RanPress.UNDO) R.string.action_undo else R.string.action_retry), { onPress(press) },
            at.onFocusChanged { if (it.hasFocus) onPress(RanPress.HOLD) },
        )
    }
    val words: @Composable (Modifier) -> Unit = { at ->
        val car = LocalDashSurface.current == DashSurface.CAR
        Text(
            line.text, at.semantics { liveRegion = LiveRegionMode.Polite }, p.onSurface.toColor(),
            style = (if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium).copy(fontWeight = FontWeight.Bold),
        )
    }
    Box(
        modifier.widthIn(max = MOST)
            // Against a window of any color, as the windows stand against each other.
            .clip(RoundedCornerShape(28.dp)).background(p.background.toColor()).padding(Dash.space2)
            .clip(Dash.panel).background(p.surface.toColor()).edged(Dash.panel)
            // A press beside the button is not for the app under it.
            .pointerInput(Unit) {}
            .padding(Dash.space3),
    ) {
        if (narrow) Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Dash.space3), Alignment.CenterVertically) {
                Marks(container, line)
                words(Modifier.weight(1f))
            }
            button(Modifier.fillMaxWidth())
        } else Row(horizontalArrangement = Arrangement.spacedBy(Dash.space4), verticalAlignment = Alignment.CenterVertically) {
            Marks(container, line)
            words(Modifier.weight(1f, fill = false))
            button(Modifier)
        }
    }
}

/** What started it and what it does, and the road between them: green once that is really there. */
@Composable
private fun Marks(container: AppContainer, line: RanLine) {
    val p = LocalPalette.current
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(TriggerChoice.of(line.trigger).icon, p.surfaceRaised, p.onSurface)
        RoadLine(if (line.state == RanState.DONE) 1f else 0f, Modifier.width(50.dp), dash = 14.dp, gap = 4.dp)
        val does = ActionChoice.of(line.action)
        val app = line.action.parameters["package"].takeIf { does == ActionChoice.OPEN_APP }
        if (app != null) AppFace(app, container.images, MARK) else Mark(does?.icon ?: R.drawable.ic_bolt, p.onSurface, p.surface)
    }
}

@Composable
private fun Mark(@DrawableRes icon: Int, ground: Int, ink: Int) =
    Box(Modifier.size(MARK).clip(RoundedCornerShape(13.dp)).background(ground.toColor()), Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(26.dp), ink.toColor())
    }

private val MARK = 44.dp
private val MOST = 760.dp

/** Narrower than this the button goes under the words. */
private val SIDE_BY_SIDE = 560.dp

/** Just before the line would go. */
private const val KNOB_MS = 7_000L
