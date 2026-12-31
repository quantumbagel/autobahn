// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay

/**
 * The phone's Home while a car display runs: how the connection is, Stop, and the ways to Settings and to the phone's own
 * dashboard. Without a car it says why the last connection failed and offers the ways to connect.
 *
 * Stop is outside the scrolling part, and nothing else ever takes its place. Nothing here depends on whether the car is
 * moving.
 *
 * Call it inside `AutobahnTheme` where [CarCompanionState.visible] is true. [onStopSimulated] ends a simulated session,
 * which `CarProjection` does not own; without it the page has no Stop for one.
 */
@Composable
fun CarCompanion(
    container: AppContainer,
    state: CarCompanionState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onStopSimulated: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val source by container.carSources.collectAsStateWithLifecycle()
    val projection = source.state.collectAsStateWithLifecycle()
    val session by remember(projection) { derivedStateOf { companionSession(projection.value) } }
    val wireless by WirelessProjection.state.collectAsStateWithLifecycle()
    val status by container.car.state.collectAsStateWithLifecycle()
    val cable by CarProjection.cableOffered.collectAsStateWithLifecycle()

    val transport = when {
        source.simulated -> CompanionTransport.SIMULATED
        wireless.active -> CompanionTransport.WIRELESS
        else -> CompanionTransport.USB
    }
    val link = companionLink(session.phase, transport == CompanionTransport.WIRELESS)
    // A Stop that does nothing is worse than none.
    val stoppable = link != CompanionLink.NONE && (transport != CompanionTransport.SIMULATED || onStopSimulated != null)
    val stop = rememberStopCheck(link)
    val title = stringResource(R.string.car_companion_title)
    val words = companionWords(link, session.phase, transport, wireless)
    val lines = listOfNotNull(words.step, R.string.car_touch_off.takeIf { session.touchOff }).map { stringResource(it) }
    val find: () -> Unit = {
        val idle = !container.carSources.value.state.value.link.isLive && !WirelessProjection.state.value.active
        // A start Android refuses comes back as the session's reason.
        if (idle && CarProjection.carModeAllowed()) CarProjection.lookForCar(context)
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(LocalPalette.current.surface.toColor())
            .safeDrawingPadding()
            .semantics { paneTitle = title },
    ) {
        // From the window alone, so Stop keeps its place and size while the session changes what is above it.
        val short = maxHeight < SHORT
        val page = Modifier.widthIn(max = Dash.pageWidth).fillMaxWidth().padding(horizontal = Dash.space6)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    page.padding(
                        top = if (short) Dash.space3 else Dash.space6,
                        bottom = if (short) Dash.space3 else Dash.space4,
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (short) Dash.space3 else Dash.space6),
                ) {
                    Header(
                        title = status.carName.takeIf { link != CompanionLink.NONE } ?: title,
                        status = stringResource(words.status),
                        live = link == CompanionLink.CONNECTED,
                        microphoneOpen = session.microphoneOpen,
                        short = short,
                        onOpenSettings = onOpenSettings,
                    )
                    if (link == CompanionLink.NONE) {
                        NoCar(container, session, wireless, container.prefs.startChoice != StartChoice.THIS_DEVICE, find)
                    }
                    if (lines.isNotEmpty()) Notice(lines)
                    if (cable && link != CompanionLink.NONE) {
                        Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) { CableOffer() }
                    }
                    ListRow(
                        title = stringResource(R.string.car_companion_phone_dashboard),
                        icon = R.drawable.ic_phone,
                        onClick = { state.showDashboard() },
                        trailing = { OpensPage() },
                    )
                }
            }

            if (stoppable) Dock(
                page, short,
                text = stringResource(
                    when {
                        link == CompanionLink.CONNECTING -> R.string.car_companion_cancel
                        link == CompanionLink.STOPPING && !stop.late -> R.string.car_companion_stopping
                        else -> R.string.car_companion_stop
                    },
                ),
                enabled = link != CompanionLink.STOPPING || stop.late,
                note = if (stop.late) stringResource(R.string.car_companion_stop_late) else null,
                onClick = {
                    // Never gated. The source is read now: a cable can replace a simulated session at any moment.
                    if (container.carSources.value.simulated) onStopSimulated?.invoke()
                    else CarProjection.stop(context)
                    stop.asked()
                },
            )
        }
    }
}

/** Below this height the page gives up spacing before it gives up what is in sight. */
private val SHORT = 480.dp

/**
 * Notices a Stop that did not end the session, from the session's real state, also one asked for elsewhere (the
 * notification, the Car page): Stop must not stay disabled behind a session that hangs while stopping.
 */
private class StopCheck {
    var taps by mutableIntStateOf(0)
    var late by mutableStateOf(false)

    fun asked() {
        taps++
    }
}

@Composable
private fun rememberStopCheck(link: CompanionLink): StopCheck {
    val check = remember { StopCheck() }
    val ended = link == CompanionLink.NONE
    val stopping = link == CompanionLink.STOPPING
    LaunchedEffect(check.taps, ended, stopping) {
        check.late = false
        if (ended) {
            check.taps = 0
        } else if (stopping || check.taps > 0) {
            delay(STOP_LATE_MILLIS)
            check.late = true
        }
    }
    return check
}

private const val STOP_LATE_MILLIS = 5_000L

@Composable
private fun Header(
    title: String,
    status: String,
    live: Boolean,
    microphoneOpen: Boolean,
    short: Boolean,
    onOpenSettings: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(Modifier.heightIn(min = Dash.TARGET), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                color = palette.onSurface.toColor(),
                maxLines = if (short) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            FlowRow(
                Modifier.padding(top = if (short) 0.dp else Dash.space1),
                horizontalArrangement = Arrangement.spacedBy(Dash.space4),
            ) {
                Row(
                    Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (live) {
                        Box(Modifier.size(8.dp).background(palette.accent.toColor(), CircleShape))
                        Spacer(Modifier.width(Dash.space2))
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurfaceMuted.toColor(),
                    )
                }
                // Not said when it appears: the microphone that opens would hear it.
                if (microphoneOpen) Row(
                    Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_mic), contentDescription = null,
                        tint = palette.accent.toColor(), modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(Dash.space1))
                    Text(
                        stringResource(R.string.control_center_microphone_car),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurface.toColor(),
                    )
                }
            }
        }
        TextButton(
            onClick = onOpenSettings,
            shape = Dash.control,
            colors = ButtonDefaults.textButtonColors(contentColor = palette.onSurface.toColor()),
            modifier = Modifier.heightIn(min = Dash.TARGET),
        ) {
            Icon(painterResource(R.drawable.ic_settings), contentDescription = null, Modifier.size(22.dp))
            Spacer(Modifier.width(Dash.space2))
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Without a car: what went wrong with its first step, and the ways to connect. Without [carMode] cars are ignored. */
@Composable
private fun NoCar(
    container: AppContainer,
    session: CompanionSession,
    wireless: WirelessStatus,
    carMode: Boolean,
    onFind: () -> Unit,
) {
    val lines = if (!carMode) listOf(stringResource(R.string.car_mode_off_detail))
    else listOfNotNull(wirelessFailure(wireless, session) ?: session.reason, session.fixes.firstOrNull())
    Column(verticalArrangement = Arrangement.spacedBy(Dash.space3)) {
        if (lines.isNotEmpty()) Notice(lines)
        if (carMode && !wireless.active) {
            WirelessFixButton(wireless.problem)
            WirelessSetup(container, remember(wireless) { mutableStateOf(null) }, retry = false, knownOnly = true)
        }
        if (carMode) PrimaryButton(
            stringResource(R.string.car_find), onFind, Modifier.fillMaxWidth(), icon = R.drawable.ic_cable,
        )
    }
}

/** Why wireless failed, as the Car page words it; null when it did not, or when the session itself knows better. */
@Composable
private fun wirelessFailure(wireless: WirelessStatus, session: CompanionSession): String? {
    if (wireless.failure == null) return null
    if (wireless.failure == WirelessStage.SESSION && wireless.problem == null && session.reason != null) return null
    val detail = wirelessDetail(wireless, session.phase)?.let { stringResource(it) } ?: return null
    return if (wireless.problem != WirelessProblem.TIMEOUT) detail
    else stringResource(R.string.projection_timeout, detail)
}

@Composable
private fun Notice(lines: List<String>) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        lines.forEach {
            Text(it, style = MaterialTheme.typography.bodyLarge, color = palette.onSurface.toColor())
        }
    }
}

@Composable
private fun Line() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalPalette.current.outline.toColor()))
}

/** Stop, the page's one fixed control, below the scrolling part. Its label wraps rather than being cut off. */
@Composable
private fun Dock(
    modifier: Modifier,
    short: Boolean,
    text: String,
    enabled: Boolean,
    note: String?,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Line()
    Column(
        modifier.padding(
            top = if (short) Dash.space2 else Dash.space4,
            bottom = if (short) Dash.space3 else Dash.space6,
        ),
        verticalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurface.toColor(),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Button(
            onClick = onClick,
            enabled = enabled,
            shape = Dash.control,
            colors = ButtonDefaults.buttonColors(
                containerColor = palette.onSurface.toColor(),
                contentColor = palette.surface.toColor(),
                disabledContainerColor = palette.surfaceRaised.toColor(),
                disabledContentColor = palette.onSurfaceMuted.toColor(),
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = Dash.TARGET),
        ) {
            Icon(painterResource(R.drawable.ic_stop), contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(Dash.space2))
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}
