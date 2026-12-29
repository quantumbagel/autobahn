// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue

import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.carlink.loadLine
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor

/** False when the person turned animations off in Android, or a power mode did. */
internal fun animationsOn(): Boolean = ValueAnimator.areAnimatorsEnabled()

/**
 * The panel at the status end of the rail, over a dimmed dashboard that keeps its size. The host already pads for the
 * rail, so the rail stays usable. [nested] is one step inside the panel: Back takes the place of Close. [asks]: what is
 * inside changes by itself, so a key already on its way must not answer it ([FocusSurface]).
 *
 * Entrance only, and none when [still]: closing, a restriction or a disconnect removes the pixels at once. Every control
 * works from the first frame.
 */
@Composable
internal fun ControlCenterPanel(
    title: String,
    nested: Boolean,
    entrance: Animatable<Float, AnimationVector1D>,
    still: Boolean,
    asks: Boolean,
    close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    val closeLabel = stringResource(if (nested) R.string.action_back else R.string.action_close)
    val outside = stringResource(R.string.panel_outside)
    val anchor = controlCenterAnchor(LocalRailEdge.current.dock)
    val corner = anchor.align(IntSize.Zero, IntSize(1, 1), LocalLayoutDirection.current)
    LaunchedEffect(entrance, still) {
        if (still) entrance.snapTo(1f) else entrance.animateTo(1f, tween(ENTER_MILLIS, easing = ENTER_EASING))
    }
    val shown = { if (still) 1f else entrance.value }
    // In place of Apps, which goes back to Home only as this comes: the dashboard is not bare between the two.
    LocalSheetExit.current?.let { exit ->
        DisposableEffect(exit, entrance, still) {
            exit.cover = shown
            onDispose { exit.cover = null }
        }
    }
    val focus = remember { FocusRequester() }
    FocusSurface(focus)
    if (asks) FocusSurface(focus, asks = true)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize()
                .graphicsLayer { alpha = shown() }
                .background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                // Keys have Close and Back; focus on the dimmed area could not be seen.
                .focusProperties { canFocus = false }
                .semantics { contentDescription = outside }
                .clickable(
                    remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = closeLabel,
                    onClick = close,
                ),
        )
        // The panel keeps above the keyboard (a reply on the phone); the scrim behind it does not move.
        Box(Modifier.fillMaxSize().imePadding().padding(Dash.space2)) {
            Surface(
                modifier = Modifier
                    .align(anchor)
                    .widthIn(max = PANEL_WIDTH)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = shown()
                        alpha = p
                        transformOrigin = TransformOrigin(corner.x.toFloat(), corner.y.toFloat())
                        scaleX = 0.92f + 0.08f * p
                        scaleY = scaleX
                        translationX = (1f - p) * (corner.x * 2 - 1) * 22.dp.toPx()
                        translationY = (1f - p) * (corner.y * 2 - 1) * 12.dp.toPx()
                    }
                    .semantics { paneTitle = title }
                    .focusRequester(focus).focusGroup(),
                shape = Dash.panel, color = palette.surface.toColor(), contentColor = palette.onSurface.toColor(),
            ) {
                Column(Modifier.padding(horizontal = Dash.space3)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (nested) IconAction(R.drawable.ic_back, closeLabel, onClick = close)
                        Text(
                            title,
                            Modifier.weight(1f).padding(horizontal = Dash.space2).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge, maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                        )
                        if (!nested) IconAction(R.drawable.ic_close, closeLabel, onClick = close)
                    }
                    content()
                }
            }
        }
    }
}

/**
 * What is happening now: the car connection with its Stop, what can be changed for now, the microphone and
 * [notifications]. The connection does not scroll, so Stop is always in the same place.
 * [close] is called before another page opens.
 */
@Composable
internal fun ColumnScope.ControlCenter(
    container: AppContainer,
    banners: BannerAvailability,
    list: LazyListState,
    close: () -> Unit,
    notifications: LazyListScope.() -> Unit,
) {
    val car = rememberCarConnection(container)
    val held = loadLine(container.carLoad.collectAsState().value)
    val hot = held == R.string.load_hot

    HorizontalDivider(color = LocalPalette.current.outline.toColor())
    ConnectionRow(container, car, close)
    LazyColumn(
        Modifier.weight(1f, fill = false),
        state = list,
        contentPadding = PaddingValues(bottom = Dash.space3),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        if (held != null) item {
            SmallText(stringResource(held), Modifier.padding(horizontal = Dash.space2), warning = hot)
        }
        if (car.detail != null) item { SmallText(car.detail, Modifier.padding(horizontal = Dash.space2)) }
        item { QuickControls(container, banners) }
        item { MicrophoneLine(container, car.microphoneOpen) }
        notifications()
    }
}

private data class CarConnection(
    val link: CompanionLink,
    val phase: Phase,
    val transport: CompanionTransport,
    val name: String?,
    val detail: String?,
    val microphoneOpen: Boolean,
)

/** The real session, from the same sources and in the same words as the companion page. */
@Composable
private fun rememberCarConnection(container: AppContainer): CarConnection {
    val source by container.carSources.collectAsState()
    val projection = source.state.collectAsState()
    // The full state changes four times a second while projecting.
    val session by remember(projection) { derivedStateOf { companionSession(projection.value) } }
    val wireless by WirelessProjection.state.collectAsState()
    val status by container.car.state.collectAsState()
    val transport = when {
        source.simulated -> CompanionTransport.SIMULATED
        wireless.active -> CompanionTransport.WIRELESS
        else -> CompanionTransport.USB
    }
    val link = companionLink(session.phase, transport == CompanionTransport.WIRELESS)
    val detail = connectionDetail(link, session.phase, wireless, session.reason)
    return CarConnection(
        link, session.phase, transport,
        name = status.carName.takeIf { link != CompanionLink.NONE },
        detail = if (detail != null) stringResource(detail) else session.reason,
        microphoneOpen = session.microphoneOpen,
    )
}

@Composable
private fun ConnectionRow(container: AppContainer, car: CarConnection, close: () -> Unit) {
    val context = LocalContext.current
    val palette = LocalPalette.current
    val host = LocalControlCenterHost.current
    val onCar = LocalDashSurface.current == DashSurface.CAR
    val none = car.link == CompanionLink.NONE
    val companion = host.openCompanion.takeIf { !onCar }
    val openLabel = stringResource(R.string.control_center_open_companion)
    val session: @Composable (Modifier) -> Unit = { modifier ->
        Row(
            modifier
                .heightIn(min = targetSize())
                .clip(Dash.control)
                .then(
                    if (companion == null) Modifier
                    else Modifier.clickable(onClickLabel = openLabel, role = Role.Button) {
                        close()
                        companion()
                    },
                )
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = Dash.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space3),
        ) {
            Icon(
                painterResource(R.drawable.ic_car), contentDescription = null,
                tint = (if (car.link == CompanionLink.CONNECTED) palette.accent else palette.onSurface).toColor(),
                modifier = Modifier.size(if (onCar) 32.dp else 24.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    car.name ?: stringResource(if (none) R.string.car_companion_none else R.string.car_companion_title),
                    style = if (onCar) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (!none) Text(
                    stringResource(companionStatus(car.link, car.phase, car.transport)),
                    style = if (onCar) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = palette.onSurfaceMuted.toColor(),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (companion != null) Icon(
                painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                tint = palette.onSurfaceMuted.toColor(), modifier = Modifier.size(20.dp),
            )
        }
    }
    val stop: @Composable (Modifier) -> Unit = { modifier ->
        if (!none && (car.transport != CompanionTransport.SIMULATED || host.stopSimulated != null)) {
            val connecting = car.link == CompanionLink.CONNECTING
            val label = stringResource(if (connecting) R.string.car_companion_cancel else R.string.car_companion_stop)
            // Never gated and never disabled, also while stopping: asking again is safe, and a session that hangs
            // must not take its Stop away. The status line says what is really happening.
            SecondaryButton(
                stringResource(if (connecting) R.string.action_cancel else R.string.control_center_stop),
                onClick = {
                    // Read now: a cable can replace a simulated session at any moment.
                    if (container.carSources.value.simulated) host.stopSimulated?.invoke()
                    else CarProjection.stop(context.applicationContext)
                },
                modifier = modifier.semantics { contentDescription = label },
                icon = if (connecting) R.drawable.ic_close else R.drawable.ic_stop,
            )
        }
    }
    if (LocalDensity.current.fontScale > STACK_ABOVE) {
        Column(Modifier.padding(bottom = Dash.space2)) {
            session(Modifier.fillMaxWidth())
            stop(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            Modifier.padding(vertical = Dash.space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            session(Modifier.weight(1f))
            stop(Modifier)
        }
    }
}

/** Overrides for now ([TemporaryControls]). None of them can grant or enable anything. */
@Composable
private fun QuickControls(container: AppContainer, banners: BannerAvailability) {
    val drawn = LocalPalette.current.appearance
    val saved = LocalControlCenterHost.current.savedAppearance
    val night by temporaryControls.night.collectAsState()
    val paused by temporaryControls.bannersPaused.collectAsState()

    // What is on screen can be a moment old, so the policy is asked again at the tap.
    fun whenAllowed(change: () -> Unit) {
        if (container.appInteraction.allowed()) change()
    }

    val tiles: @Composable (Modifier) -> Unit = { modifier ->
        if (saved != null) QuickToggle(
            R.drawable.ic_appearance, stringResource(R.string.control_center_night),
            stringResource(nightState(drawn, forNow = night != null)),
            on = drawn == Appearance.NIGHT, enabled = saved != Appearance.HIGH_CONTRAST, modifier,
        ) { on -> whenAllowed { temporaryControls.showNight(on, saved) } }
        QuickToggle(
            R.drawable.ic_alerts, stringResource(R.string.control_center_banners),
            stringResource(bannersState(banners, paused)),
            on = banners == BannerAvailability.READY && !paused, enabled = banners == BannerAvailability.READY, modifier,
        ) { on -> whenAllowed { temporaryControls.pauseBanners(!on) } }
    }
    if (LocalDensity.current.fontScale > STACK_ABOVE) {
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) { tiles(Modifier.fillMaxWidth()) }
    } else {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            tiles(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun QuickToggle(
    @DrawableRes icon: Int,
    title: String,
    state: String,
    on: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    val car = LocalDashSurface.current == DashSurface.CAR
    val text = (if (enabled) palette.onSurface else palette.onSurfaceMuted).toColor()
    Row(
        modifier
            .heightIn(min = targetSize())
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { stateDescription = state }
            .padding(horizontal = Dash.space3, vertical = Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        Icon(
            painterResource(icon), contentDescription = null,
            tint = if (on) palette.accent.toColor() else text,
            modifier = Modifier.size(if (car) 28.dp else 24.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = text)
            // The switch already announces this as its state.
            Text(
                state, Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor(),
            )
        }
    }
}

/** A privacy fact, not a control. Talk can be listening from the other display. */
@Composable
private fun MicrophoneLine(container: AppContainer, carOpen: Boolean) {
    val palette = LocalPalette.current
    val assistant = container.assistant
    val talkOn by assistant.openOn.collectAsState()
    // With Talk closed nothing captures, and the assistant's runtime need not be asked (or built).
    val listening = if (talkOn == null) false else {
        val talk by assistant.runtime.talk.collectAsState()
        talk.mic == MicState.LISTENING || talk.mic == MicState.HEARING_SPEECH
    }
    val dictating by container.spokenMessages.ear.microphone.collectAsState()
    val open = dictating ?: openMicrophone(carOpen, listening, assistant.microphone())
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Dash.space2, vertical = Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        Icon(
            painterResource(R.drawable.ic_mic), contentDescription = null,
            tint = (if (open != null) palette.accent else palette.onSurfaceMuted).toColor(),
            modifier = Modifier.size(24.dp),
        )
        Text(
            stringResource(microphoneState(open)),
            style = if (LocalDashSurface.current == DashSurface.CAR) MaterialTheme.typography.bodyLarge
            else MaterialTheme.typography.bodyMedium,
            color = (if (open != null) palette.onSurface else palette.onSurfaceMuted).toColor(),
        )
    }
}

@Composable
private fun SmallText(text: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    val palette = LocalPalette.current
    Text(
        text, modifier,
        style = if (LocalDashSurface.current == DashSurface.CAR) MaterialTheme.typography.bodyLarge
        else MaterialTheme.typography.bodyMedium,
        color = (if (warning) palette.warning else palette.onSurfaceMuted).toColor(),
    )
}

private val PANEL_WIDTH = 396.dp

/** From this text size on, Stop and the two toggles go below each other instead of side by side. */
private const val STACK_ABOVE = 1.3f

private const val ENTER_MILLIS = 220
private val ENTER_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)
