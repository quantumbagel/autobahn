// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.IncomingCall
import dev.quantumbagel.autobahn.banners.phoneCalls
import dev.quantumbagel.autobahn.places.NextTurn
import dev.quantumbagel.autobahn.places.placesTileShown
import dev.quantumbagel.autobahn.places.routeAhead
import dev.quantumbagel.autobahn.places.turnHidden
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay

/**
 * What the road brings, over whatever the display shows: a ringing phone on the car display (on the phone Android shows
 * it), whether another place may end the running route, where no Navigation tile asks that, and the next turn while one
 * window hides it. [front] is the app of a window brought to the front. Compose it last, with [LocalRailEdge] around it.
 *
 * One at a time ([roadItem]). Over Control Center they come along the bottom, so its Stop stays in sight.
 */
@Composable
internal fun RoadOverlay(container: AppContainer, front: String?) {
    val onCar = LocalDashSurface.current == DashSurface.CAR
    val ringing by phoneCalls.ringing.collectAsState()
    val turn by routeAhead.turn.collectAsState()
    val ui by container.controller.stateOn(onCar).collectAsState()
    val places by container.places.state.collectAsState()
    val guest by container.guests.state.collectAsState()
    val running by routeAhead.running.collectAsState()
    val talk by container.assistant.openOn.collectAsState()
    val workspace = if (onCar) container.carWorkspace else container.phoneWorkspace
    val panel = workspace.center || workspace.bannerDetail || ui.sheetFor(onCar) != null ||
            talk == (if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)
    val waiting = places?.instead
    // With no route left to give up there is nothing to ask. A map app can take its notification away for a moment.
    LaunchedEffect(waiting, running) {
        if (waiting == null || running != null) return@LaunchedEffect
        delay(ROUTE_OVER_MS)
        container.places.keepRoute()
    }
    val call = ringing.takeIf { onCar }
    val ahead = turn?.takeIf { !ui.editingOn(onCar) && turnHidden(ui, guest, front, onCar, it.packageName) }
    val instead = waiting?.takeIf { !placesTileShown(ui, front) }
    val item = roadItem(call != null, instead != null, ahead != null, panel) ?: return
    BoxWithConstraints(Modifier.fillMaxSize().padding(LocalRailEdge.current.room())) {
        val at = Modifier.align(if (workspace.center) Alignment.BottomCenter else Alignment.TopCenter)
        when (item) {
            RoadItem.CALL -> call?.let { key(it.key) { CallCard(it, at) } }
            RoadItem.ROUTE -> instead?.let {
                RouteQuestion(it.label, { container.places.replaceRoute(onCar) }, container.places::keepRoute, at)
            }

            RoadItem.TURN -> ahead?.let { TurnLine(it, roomy = maxWidth >= ROOMY, at) }
        }
    }
}

internal enum class RoadItem { CALL, ROUTE, TURN }

/** What is shown now. The turn asks nothing, so it steps aside for a [panel], whose title and Close it would cover. */
internal fun roadItem(call: Boolean, question: Boolean, turn: Boolean, panel: Boolean): RoadItem? = when {
    call -> RoadItem.CALL
    question -> RoadItem.ROUTE
    turn && !panel -> RoadItem.TURN
    else -> null
}

/** One line. It takes no touches: the window under it goes on as if it were not there. [roomy]: "Arrive" fits too. */
@Composable
private fun TurnLine(turn: NextTurn, roomy: Boolean, modifier: Modifier) {
    val palette = LocalPalette.current
    val what = turn.turn ?: turn.road.orEmpty()
    val arrival = turn.eta?.let { stringResource(R.string.turn_arrival, it) }
    val spoken = listOfNotNull(stringResource(R.string.turn_spoken, turn.distance, what), arrival).joinToString(". ")
    Row(
        modifier.padding(Dash.space2).widthIn(max = 640.dp).clip(Dash.control).background(palette.rail.toColor())
            .clearAndSetSemantics { contentDescription = spoken }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        val ink = palette.onRail.toColor()
        Icon(painterResource(R.drawable.ic_navigation), contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
        Text(turn.distance, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = 1)
        Text(
            what, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, color = ink,
            maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
        )
        (if (roomy) arrival else turn.eta)?.let {
            Text(it, style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1)
        }
    }
}

/**
 * A panel along the top that comes by itself. A key that is already on its way must not answer it, so the first one after
 * it opened only lights a control ([FocusSurface]).
 */
@Composable
private fun RoadPanel(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    val focus = remember { FocusRequester() }
    FocusSurface(focus, asks = true)
    Surface(
        modifier.padding(Dash.space2).widthIn(max = 640.dp).fillMaxWidth().semantics { paneTitle = title }
            .focusRequester(focus).focusGroup(),
        shape = Dash.panel, color = palette.surfaceRaised.toColor(), contentColor = palette.onSurface.toColor(),
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.padding(start = Dash.space4, end = Dash.space1, top = Dash.space1, bottom = Dash.space3), content = content,
        )
    }
}

/** A route is running and another place was chosen: by an automation, a shared address, or a tile that is hidden now. */
@Composable
private fun RouteQuestion(place: String, go: () -> Unit, keep: () -> Unit, modifier: Modifier) {
    val question = stringResource(R.string.route_replace, place)
    RoadPanel(question, modifier) {
        Text(
            question,
            Modifier.padding(vertical = Dash.space3).semantics { liveRegion = LiveRegionMode.Assertive },
            style = MaterialTheme.typography.titleLarge, maxLines = 1 + labelLines(), overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.padding(end = Dash.space3), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            SecondaryButton(stringResource(R.string.route_keep), keep, Modifier.weight(1f))
            PrimaryButton(stringResource(R.string.route_go), go, Modifier.weight(1f), icon = R.drawable.ic_navigation)
        }
    }
}

/** Who calls, and the buttons the calling app itself offers. The call and its sound stay with the phone and the car. */
@Composable
private fun CallCard(call: IncomingCall, modifier: Modifier) {
    val palette = LocalPalette.current
    val app = bannerApp(call.packageName)
    // A press is Android's to carry out. Still ringing a few seconds later, it did not work.
    var pressed by remember { mutableStateOf(false) }
    var stuck by remember { mutableStateOf(false) }
    fun press(action: () -> Boolean) {
        pressed = action()
        stuck = !pressed
    }
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        delay(STUCK_MS)
        pressed = false
        stuck = true
    }
    val incoming = stringResource(R.string.call_unknown)
    val through = if (app.label.isEmpty()) incoming else stringResource(R.string.call_incoming, app.label)
    val status = when {
        pressed -> stringResource(R.string.call_working)
        stuck -> stringResource(R.string.call_failed)
        // Without a name the line above says that it is a call.
        call.caller == null -> app.label
        else -> through
    }
    RoadPanel(through, modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        ) {
            Icon(
                painterResource(R.drawable.ic_call), contentDescription = null,
                tint = palette.accent.toColor(), modifier = Modifier.size(32.dp),
            )
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }) {
                Text(
                    call.caller ?: incoming,
                    style = MaterialTheme.typography.titleLarge, maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status, style = MaterialTheme.typography.bodyLarge, color = palette.onSurfaceMuted.toColor(),
                    maxLines = 1 + labelLines(), overflow = TextOverflow.Ellipsis,
                )
                if (call.answer == null && !pressed && !stuck) Text(
                    stringResource(R.string.call_on_phone), style = MaterialTheme.typography.bodyLarge,
                )
            }
            IconAction(R.drawable.ic_close, stringResource(R.string.call_hide)) { phoneCalls.hide() }
        }
        if (call.answer != null || call.decline != null) Row(
            Modifier.padding(end = Dash.space3), horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            call.decline?.let {
                SecondaryButton(
                    stringResource(R.string.call_decline), { press(it) }, Modifier.weight(1f), enabled = !pressed,
                )
            }
            call.answer?.let {
                PrimaryButton(
                    stringResource(R.string.call_answer), { press(it) }, Modifier.weight(1f), enabled = !pressed,
                    icon = R.drawable.ic_call,
                )
            }
        }
    }
}

private const val STUCK_MS = 4_000L

/** How long a route must be over before the question about it goes. */
private const val ROUTE_OVER_MS = 3_000L

/** From this width on the turn line has room for "Arrive" beside what to do. */
private val ROOMY = 480.dp
