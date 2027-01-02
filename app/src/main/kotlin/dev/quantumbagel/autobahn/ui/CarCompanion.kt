// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.settings.Wordmark
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay

/** The phone's starting page. Only the dashboard opens app windows. */
@Composable
fun CarCompanion(
    container: AppContainer,
    state: CarCompanionState,
    onOpenSettings: () -> Unit,
    onOpenCar: () -> Unit,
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
    val words = companionWords(link, session.phase, transport, wireless, session.black, lasting(session.black), wirelessInternet(wireless))
    val lines = listOfNotNull(
        words.step?.let { stringResource(it) },
        if (session.touchOff) stringResource(R.string.car_touch_off) else null,
        if (link == CompanionLink.CONNECTED) parkAutomationWarning(container) else null,
    )
    val liveKey = connectedKey(status)
    val live = link != CompanionLink.NONE
    val previous by container.carDisplays.lastDisplay.collectAsStateWithLifecycle()
    val last = previous?.car
    // Never show the previous car's name or photo over a connection to a different car.
    val key = if (live) liveKey else last?.key
    val autoName = if (live) status.carName else last?.name
    val certificate by container.certificate.collectAsStateWithLifecycle()
    val palette = LocalPalette.current
    var asking by remember(link) { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    fun stopDisplay() {
        if (container.carSources.value.simulated) onStopSimulated?.invoke()
        else CarProjection.stop(context)
        stop.asked()
    }
    // Only the explicit handoff opens a phone dashboard on disconnect. Wait for the car to let go.
    LaunchedEffect(moving, link, status.phase) {
        if (moving && !live && status.phase == CarLinkPhase.NONE) {
            moving = false
            state.showDashboard()
        }
    }
    // Keep the handoff state above the loading gate. No setup action should flash while a saved car is loading.
    if (!live && !container.safeStart && (previous == null || certificate == null)) return
    val profile = rememberCarProfile(context, key.takeUnless { source.simulated || container.safeStart })
    if (!live && profile.key != null && !profile.ready) return
    if (asking) Question(
        stringResource(R.string.companion_move_title),
        stringResource(R.string.companion_move_detail),
        confirm = stringResource(R.string.companion_move_confirm),
        dismiss = stringResource(R.string.action_cancel),
        onConfirm = { asking = false; moving = true; stopDisplay() },
        onDismiss = { asking = false },
    )

    CompositionLocalProvider(LocalOnPaper provides true) {
        BoxWithConstraints(
            modifier.fillMaxSize().background(palette.surface.toColor()).safeDrawingPadding().semantics { paneTitle = title },
        ) {
            val short = maxHeight < SHORT
            val width = Modifier.widthIn(max = Dash.pageWidth).fillMaxWidth().padding(horizontal = Dash.space6)
            val idle = !live && key == null && session.reason == null && wireless.failure == null && certificate == IdentityStatus.None
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(width.padding(vertical = Dash.space3), verticalArrangement = Arrangement.spacedBy(Dash.space4)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Wordmark()
                            IconAction(R.drawable.ic_settings, stringResource(R.string.settings_title), onClick = onOpenSettings)
                        }
                        if (idle) {
                            CarLink(0f, false, Modifier.padding(vertical = if (short) Dash.space2 else Dash.space8))
                            Text(
                                stringResource(R.string.companion_choose), Modifier.semantics { heading() },
                                style = MaterialTheme.typography.headlineMedium, color = palette.onSurface.toColor(),
                            )
                            ListRow(
                                stringResource(R.string.companion_set_up), icon = R.drawable.ic_car,
                                ground = palette.surface.toColor(), onClick = onOpenCar, trailing = { OpensPage() },
                            )
                            OpenOnPhone(false, true, state::showDashboard)
                        } else {
                            if (key != null) CarPortrait(
                                container, key, autoName ?: stringResource(R.string.companion_my_car),
                                profile, short,
                            ) else {
                                val look = linkLook(projection.value, wireless, certificate)
                                if (!short) CarLink(look.done, look.there, broken = look.broken != null)
                                Text(
                                    autoName ?: title, Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineMedium, color = palette.onSurface.toColor(),
                                )
                            }
                            Text(
                                stringResource(if (!live && key != null) R.string.car_phase_idle else words.status),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyLarge, color = palette.onSurfaceMuted.toColor(),
                            )
                            if (session.microphoneOpen) Row(
                                Modifier.semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Dash.space2),
                            ) {
                                Icon(painterResource(R.drawable.ic_mic), null, Modifier.size(20.dp), palette.onSurface.toColor())
                                Text(stringResource(R.string.control_center_microphone_car), color = palette.onSurface.toColor())
                            }
                            if (!live) Connect(container, session, wireless, certificateUse(projection.value, wireless, certificate), autoName, onOpenCar)
                            if (lines.isNotEmpty()) Notice(lines)
                            if (cable && live) CableOffer()
                            if (stoppable) OpenOnPhone(
                                transfer = !source.simulated, enabled = !moving && link != CompanionLink.STOPPING,
                            ) {
                                if (source.simulated) state.showDashboard() else asking = true
                            }
                        }
                    }
                }
                if (stoppable) Dock(
                    width, short,
                    text = stringResource(when (link) {
                        CompanionLink.CONNECTING -> R.string.car_companion_cancel
                        CompanionLink.STOPPING -> if (stop.late) R.string.car_companion_stop else R.string.car_companion_stopping
                        else -> R.string.car_companion_stop
                    }),
                    enabled = link != CompanionLink.STOPPING || stop.late,
                    note = if (stop.late) stringResource(R.string.car_companion_stop_late) else null,
                    onClick = ::stopDisplay,
                ) else if (!idle) {
                    Column(width.padding(bottom = Dash.space4)) {
                        Line()
                        OpenOnPhone(false, true, state::showDashboard)
                    }
                }
            }
        }
    }
}

@Composable
private fun OpenOnPhone(transfer: Boolean, enabled: Boolean, onClick: () -> Unit) {
    ListRow(
        title = stringResource(if (transfer) R.string.companion_move else R.string.car_companion_phone_dashboard),
        icon = R.drawable.ic_phone, enabled = enabled, onClick = onClick, trailing = { OpensPage() },
        ground = if (transfer) LocalPalette.current.surfaceRaised.toColor() else LocalPalette.current.surface.toColor(),
    )
}

@Composable
private fun CarPortrait(container: AppContainer, key: String, autoName: String, profile: CarProfile, short: Boolean) {
    var editing by rememberSaveable(key) { mutableStateOf(false) }
    if (profile.key != null && !profile.ready) return
    val edit = stringResource(R.string.car_profile_edit)
    val palette = LocalPalette.current
    val canEdit = profile.ready
    val click = if (canEdit) Modifier.clickable(role = Role.Button, onClickLabel = edit) { editing = true } else Modifier
    Column(Modifier.fillMaxWidth().then(click), verticalArrangement = Arrangement.spacedBy(Dash.space6)) {
        if (!short) {
            val photo = profile.photo
            if (photo == null) SavedDashboardPreview(container, key)
            else Image(
                photo, null, Modifier.fillMaxWidth().aspectRatio(1.96f).clip(Dash.group),
                contentScale = ContentScale.Crop,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
            Text(
                profile.name ?: autoName,
                Modifier.weight(1f, fill = false).semantics { heading() },
                color = palette.onSurface.toColor(), style = MaterialTheme.typography.headlineMedium,
            )
            if (canEdit) Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(20.dp), palette.onSurfaceMuted.toColor())
        }
    }
    if (editing && canEdit) CarProfileEditor(profile, autoName, onDismiss = { editing = false }) {
        SavedDashboardPreview(container, key)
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

/** A cable starts on attachment. The Car page can also check it when Android didn't tell us about it. */
@Composable
private fun Connect(
    container: AppContainer, session: CompanionSession, wireless: WirelessStatus, use: CertificateUse?, displayName: String?, onOpenCar: () -> Unit,
) {
    val picker = remember(use) { mutableStateOf<WirelessPicker?>(null) }
    if (picker.value == null && use != CertificateUse.REPLACED) {
        val wirelessReason = wirelessFailure(wireless, session)
        val lines = if (wirelessReason != null) listOf(wirelessReason) else listOfNotNull(session.reason, session.fixes.firstOrNull())
        if (lines.isNotEmpty()) Notice(lines)
    }
    val action = stringResource(companionCarAction(use))
    if (use == null || use == CertificateUse.REFUSED) {
        PrimaryButton(action, onOpenCar, Modifier.fillMaxWidth())
        return
    }
    val cableFailed = session.reason != null && wireless.failure == null && use != CertificateUse.REPLACED
    if (picker.value == null) {
        if (cableFailed) PrimaryButton(action, onOpenCar, Modifier.fillMaxWidth(), icon = R.drawable.ic_cable)
        else ListRow(
            title = action, detail = stringResource(R.string.car_usb_help_detail), icon = R.drawable.ic_cable,
            ground = LocalPalette.current.surface.toColor(), onClick = onOpenCar, trailing = { OpensPage() },
        )
        WirelessFixButton(wireless.problem)
    }
    WirelessSetup(container, picker, retry = false, knownOnly = true, displayName = displayName, main = !cableFailed || picker.value != null)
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
            .clip(Dash.group)
            .background(palette.surface.toColor()).edged(Dash.group)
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
        InkButton(text, onClick, Modifier.fillMaxWidth(), enabled, R.drawable.ic_stop)
    }
}
