// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.IdentityVault
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.usb.CarPreflight
import dev.quantumbagel.autobahn.car.usb.PreflightFacts
import dev.quantumbagel.autobahn.car.usb.PreflightLine
import dev.quantumbagel.autobahn.car.usb.UsbAccessoryPort
import dev.quantumbagel.autobahn.car.wireless.KnownCar
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarDefaultRow
import dev.quantumbagel.autobahn.carlink.CarDefaultScreens
import dev.quantumbagel.autobahn.carlink.CarHeadline
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarLabel
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarPictures
import dev.quantumbagel.autobahn.carlink.CarScreenPresenter
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.drive.CarDataLine
import dev.quantumbagel.autobahn.drive.CarDataPresenter
import dev.quantumbagel.autobahn.drive.CarOffer
import dev.quantumbagel.autobahn.drive.GearDeliveryView
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.onboarding.rememberNotificationPermission
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DeskSurface
import dev.quantumbagel.autobahn.settings.ChoiceRow
import dev.quantumbagel.autobahn.settings.ExpandMark
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.Palette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.GearExplanation
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.vehicle.policy.LearnedDelivery
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.ui.appWindowsStateWord
import dev.quantumbagel.autobahn.windows.wire.Capability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Car page, shared by Settings and the first-launch "Car screen" path. The connection first: one headline, one step
 * and one main action, or Stop. Then one row each for the certificate, the connection's details and every car, with what
 * is needed seldom folded behind it. What needs attention is never behind a row. The phone stays usable here while
 * projecting.
 */
@Composable
fun CarScreenContent(container: AppContainer, ui: HomeUiState, palette: Palette, onOpenAppWindows: () -> Unit) {
    val context = LocalContext.current
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val status by container.car.state.collectAsState()
    var choice by remember { mutableStateOf(container.prefs.startChoice) }
    val notifications = rememberNotificationAsk()
    val carOn = choice != StartChoice.THIS_DEVICE
    val live = projection.link.isLive
    val phase = projection.phase

    val wireless by WirelessProjection.state.collectAsState()
    val connecting = live || wireless.active
    val wirelessStatus = wireless.takeIf { it.active || (carOn && !live && !source.simulated && it.failure != null) }
    val certificate = certificateReady(container)
    val canChoose = offersWireless(carOn, source.simulated, connecting)
    val picker = remember(canChoose, wireless) { mutableStateOf<WirelessPicker?>(null) }
    val picking = picker.value != null
    val tried = remember { mutableStateOf<KnownCar?>(null) }
    val known by remember(context) { WirelessProjection.known(context) }.cars.collectAsState()

    // USB checks and advice do not apply while choosing a wireless car or bringing up its link.
    val usb = if (!live && wirelessStatus == null && !picking) usbNow(phase) else null
    val cable = usb?.let { Cable.of(it.facts, used = carriedASession(projection.usb) && !it.fresh) }

    // How this car's gear is treated, re-read on every vehicle frame (once a second): the hold changes with time. Kept
    // in a state object so only the sections that read it recompose.
    val gear = remember(status.carKey) { mutableStateOf<GearDeliveryView?>(null) }
    val gearActive = status.phase != CarLinkPhase.NONE
    LaunchedEffect(status.carKey, gearActive) {
        if (!gearActive) {
            gear.value = null
            return@LaunchedEffect
        }
        container.vehicleFeed.frames.collect {
            gear.value = withContext(Dispatchers.IO) { container.gearSettings.view(status.carKey) }
        }
    }

    // A wireless setup that never became a session leaves the shared state with what an earlier one ended with.
    val told = wirelessStatus == null || wirelessStatus.failure == WirelessStage.SESSION
    var replaced by remember(projection.generation) { mutableStateOf(false) }
    val refused = carOn && told && !connecting && !replaced &&
            CarScreenPresenter.diagnosis(projection)?.code == DiagnosisCode.IDENTITY_REJECTED.code
    // One main action on the page: a certificate that is missing or was refused, else the cable that is in, else a wireless car.
    val usbMain = certificate == true && !refused && cable?.connects == true
    val find = {
        notifications.askThen {
            if (picker.value == null && !WirelessProjection.state.value.active && !source.state.value.link.isLive) {
                CarProjection.lookForCar(context)
            }
        }
    }

    SectionTitle(stringResource(R.string.car_link_title))
    if (!carOn && !connecting) {
        ConnectionCard(stringResource(R.string.car_mode_off_title), listOf(stringResource(R.string.car_mode_off_detail)))
        PrimaryButton(
            stringResource(R.string.car_mode_turn_on),
            onClick = {
                container.prefs.startChoice = StartChoice.CAR_SCREEN
                choice = StartChoice.CAR_SCREEN
                notifications.askThen {}
            },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        if (!picking) {
            ConnectionStatus(projection, wirelessStatus, source.simulated, certificate, cable, wirelessCar = known.isNotEmpty())
            if (connecting) {
                StopButton(phase, wireless.active) {
                    // Read now: a cable can replace a simulated session at any moment.
                    if (container.carSources.value.simulated) container.developer?.stopSimulated?.invoke()
                    else CarProjection.stop(context)
                }
                if (wireless.active) CableOffer()
            } else if (usbMain) {
                PrimaryButton(
                    stringResource(R.string.car_find), onClick = find, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_cable,
                )
            }
        }
        if (status.phase == CarLinkPhase.CONNECTED) LostCarData(gear)
        if (notifications.showDenied(connecting)) {
            ListRow(
                title = stringResource(R.string.car_notifications_off_title),
                detail = stringResource(R.string.car_notifications_off_detail),
                icon = R.drawable.ic_warning,
                onClick = notifications::turnOn,
                trailing = { OpensPage() },
            )
        }
        if (canChoose) {
            WirelessSetup(
                container, picker, retry = wirelessStatus != null && !refused, main = certificate == true && !usbMain && !refused,
                problem = wirelessStatus?.problem, tried = tried,
            )
        }
        if (!connecting && !picking) {
            ConnectionHelp(
                usb?.lines.orEmpty(), if (told) otherSteps(projection, cable) else emptyList(), onFind = find.takeUnless { usbMain },
            )
        }
    }
    CertificateSetup(container, needed = carOn || connecting, refused = refused, onStored = { replaced = true })

    val appWindows by container.windows.mode.collectAsState()
    val windowsOn = appWindows is ModeState.On
    if (!windowsOn) AppWindowsRow(appWindows, onOpenAppWindows)
    if (carOn || connecting) WhileLocked(container)

    val showCar = describesThisCar(wireless.active, phase, status.phase)
    ConnectionDetails(container, source.label, wirelessStatus, projection, status, gear, usb?.lines) {
        if (showCar) CarPreview(container, status, palette)
        if (windowsOn) AppWindowsRow(appWindows, onOpenAppWindows)
    }
    Body(stringResource(R.string.car_setup_untested), muted = true)

    if (showCar) YourCars(container, status, projection, ui.namedScreens, gear, overWireless = wireless.active)
}

/**
 * Whether apps in the car's windows go on while the phone is locked. Asked once, in the first setup or here, with what a yes
 * means in front of the buttons; after that it is a switch that says the same.
 */
@Composable
internal fun WhileLocked(container: AppContainer) {
    val answer by container.prefs.answer.collectAsState()
    val mode by container.windows.mode.collectAsState()
    if ((mode as? ModeState.On)?.let { Capability.WHILE_LOCKED !in it.capabilities } == true) {
        return Body(stringResource(R.string.car_locked_unsupported), muted = true)
    }
    val means = stringResource(R.string.car_locked_means)
    val once = stringResource(R.string.car_locked_once)
    val allowed = answer?.carWhileLocked
    if (allowed != null) return SettingsGroup {
        SwitchRow(stringResource(R.string.car_locked_setting), allowed, detail = "$means $once") { container.prefs.carWhileLocked = it }
    }
    val palette = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().clip(Dash.control).background(palette.surfaceRaised.toColor()).padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        Text(
            stringResource(R.string.car_locked_question), style = MaterialTheme.typography.titleMedium,
            color = palette.onSurface.toColor(), modifier = Modifier.semantics { heading() },
        )
        Body(means)
        Body(once)
        Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
            // Neither stands out: it is the person's choice, and no is a good answer.
            for ((label, yes) in listOf(R.string.car_locked_deny to false, R.string.car_locked_allow to true)) SecondaryButton(
                stringResource(label), onClick = { container.prefs.carWhileLocked = yes }, modifier = Modifier.weight(1f), onCard = true,
            )
        }
    }
}

/** Whether a certificate that can be used now is stored; null while that is still being read. */
@Composable
private fun certificateReady(container: AppContainer): Boolean? {
    val vault by produceState<IdentityVault?>(null) { value = withContext(Dispatchers.IO) { container.identityVault } }
    val v = vault ?: return null
    val status by v.status.collectAsState()
    return status is IdentityStatus.Ready
}

/** [fresh]: no car was plugged in at some look since the phase changed, so one that is now came after the session. */
private class UsbNow(val facts: PreflightFacts, val lines: List<PreflightLine>, val fresh: Boolean)

/**
 * What USB shows, looked at again with every [phase], when the page comes back to the front (Android's question or the
 * other app that took the car were in front of it) and when a car is unplugged. Null until the first look.
 */
@Composable
private fun usbNow(phase: Phase): UsbNow? {
    val app = LocalContext.current.applicationContext
    var looks by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { looks++ }
    DisposableEffect(app) {
        val gone = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                looks++
            }
        }
        ContextCompat.registerReceiver(
            app, gone, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { app.unregisterReceiver(gone) }
    }
    var fresh by remember(phase) { mutableStateOf(false) }
    val now by produceState<UsbNow?>(null, phase, looks) {
        val facts = withContext(Dispatchers.IO) { UsbAccessoryPort.preflight(app) }
        if (facts.accessories?.none { it.matches } == true) fresh = true
        value = UsbNow(facts, CarPreflight.check(facts), fresh)
    }
    return now
}

/** The connection in one headline and at most two sentences, said by a screen reader when it changes. */
@Composable
private fun ConnectionCard(title: String, lines: List<String>, warning: Boolean = false) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Dash.control)
            .background(palette.surfaceRaised.toColor())
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(Dash.space4),
        horizontalArrangement = Arrangement.spacedBy(Dash.space3),
    ) {
        if (warning) {
            Icon(
                painterResource(R.drawable.ic_warning), contentDescription = null,
                tint = palette.warning.toColor(), modifier = Modifier.size(24.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(Dash.space1)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = palette.onSurface.toColor())
            lines.forEach { Text(it, style = MaterialTheme.typography.bodyLarge, color = palette.onSurfaceMuted.toColor()) }
        }
    }
}

/**
 * What the connection is doing, or what went wrong with the one thing to do next. [cable] is null while it is not looked
 * at. [wirelessCar]: a car can be connected to over wireless with one tap.
 */
@Composable
private fun ConnectionStatus(
    projection: ProjectionState,
    wireless: WirelessStatus?,
    simulated: Boolean,
    certificate: Boolean?,
    cable: Cable?,
    wirelessCar: Boolean,
) {
    val view = CarScreenPresenter.status(projection)
    val failure = CarScreenPresenter.diagnosis(projection)
    val setup = wireless?.let { wirelessDetail(it, projection.phase) }
    // A session that failed explains itself better than the setup step it was.
    val session = wireless?.active == false && wireless.failure == WirelessStage.SESSION && wireless.problem == null && view.reason != null
    val live = projection.link.isLive
    when {
        wireless != null && setup != null && !session -> ConnectionCard(
            stringResource(if (wireless.active) R.string.car_phase_connecting else R.string.car_wireless_failed),
            listOf(stringResource(setup)), warning = !wireless.active,
        )

        live || wireless?.active == true -> {
            val touchOff = touchIsOff(projection)
            val title = if (view.headline != CarHeadline.CONNECTED) headlineText(view.headline) else when {
                simulated -> R.string.car_companion_simulated
                wireless?.active == true -> R.string.car_companion_wireless
                else -> R.string.car_companion_usb
            }
            val line = when {
                touchOff -> R.string.car_touch_off
                projection.phase == Phase.ASKING_PERMISSION -> R.string.projection_usb_wait
                view.reconnected -> R.string.connection_reconnected
                view.headline == CarHeadline.WAITING_FOR_CAR_SCREEN -> R.string.car_phase_car_screen_detail
                view.headline == CarHeadline.DISCONNECTING -> R.string.car_phase_stopping_detail
                else -> null
            }
            ConnectionCard(stringResource(title), listOfNotNull(line?.let { stringResource(it) }), warning = touchOff)
        }

        view.reason != null && !endedAsExpected(projection) -> {
            val noCar = foundNoCar(projection)
            val step = ownStep(failure?.code, noCar, cable)?.let { stringResource(it) }
                ?: view.fixes.firstOrNull() ?: cable?.let { stringResource(cableStep(it)) }
            ConnectionCard(
                if (noCar) stringResource(R.string.car_usb_no_car) else failure?.title ?: stringResource(R.string.car_phase_ended),
                listOfNotNull(if (noCar) stringResource(R.string.car_usb_no_car_detail) else view.reason, step), warning = true,
            )
        }

        else -> {
            val step = when {
                certificate == false -> R.string.car_needs_certificate
                cable == Cable.NONE && wirelessCar -> R.string.car_idle_wireless
                else -> cable?.let(::cableStep)
            }
            ConnectionCard(
                stringResource(headlineText(view.headline)),
                listOfNotNull(
                    // That the person stopped it or pulled the cable is no news to them; that the car did is.
                    view.reason.takeIf { failure?.code == DiagnosisCode.HEAD_UNIT_ENDED.code },
                    step?.let { stringResource(it) },
                ),
            )
        }
    }
}

/** What else `:car` advises about a failure besides the step the status gives. */
private fun otherSteps(projection: ProjectionState, cable: Cable?): List<String> {
    if (projection.link.isLive || endedAsExpected(projection)) return emptyList()
    val fixes = CarScreenPresenter.status(projection).fixes
    val own = ownStep(CarScreenPresenter.diagnosis(projection)?.code, foundNoCar(projection), cable)
    return if (own != null) fixes else fixes.drop(1)
}

/** Ends the connection or, before anything of ours shows, the attempt. Never disabled: asking again is safe. */
@Composable
private fun StopButton(phase: Phase, wirelessActive: Boolean, onStop: () -> Unit) {
    val attempt = companionLink(phase, wirelessActive) == CompanionLink.CONNECTING
    SecondaryButton(
        stringResource(if (attempt) R.string.car_companion_cancel else R.string.car_companion_stop),
        onClick = onStop, modifier = Modifier.fillMaxWidth(), icon = if (attempt) R.drawable.ic_close else R.drawable.ic_stop,
    )
}

/** The car stopped sending its data, or has gone quiet while Park is kept: automations wait, so it is not folded away. */
@Composable
private fun LostCarData(gear: MutableState<GearDeliveryView?>) {
    val problem = gear.value?.explanation?.let(::carDataProblem) ?: return
    StatusRow(stringResource(R.string.gear_title), stringResource(R.string.car_data_stopped), carDataText(problem), ready = false)
}

private fun carDataProblem(g: GearExplanation): CarDataLine? =
    CarDataPresenter.lines(g).firstOrNull { it is CarDataLine.SensorsLost || it is CarDataLine.Quiet }

/**
 * Why nothing may happen when a car is plugged in: other apps, ports and Android's question, with what [more] a failure
 * advised. [onFind] null: Connect via USB is already the page's main action.
 */
@Composable
private fun ConnectionHelp(lines: List<PreflightLine>, more: List<String>, onFind: (() -> Unit)?) {
    var open by rememberSaveable { mutableStateOf(false) }
    FoldRow(
        stringResource(R.string.car_help_title), open, { open = it },
        detail = stringResource(R.string.car_help_detail), icon = R.drawable.ic_info,
    )
    if (open) Folded {
        more.forEach { Body(it) }
        lines.filter { it.needsAttention }.forEach { StatusRow(it.title, "", it.sentence, ready = false) }
        Body(stringResource(R.string.car_help_ports))
        if (onFind != null) {
            SecondaryButton(stringResource(R.string.car_find), onFind, Modifier.fillMaxWidth(), icon = R.drawable.ic_cable)
        }
    }
}

@Composable
private fun AppWindowsRow(mode: ModeState, onOpen: () -> Unit) {
    ListRow(
        title = stringResource(R.string.car_app_windows_title),
        detail = if (mode is ModeState.On) null else stringResource(R.string.car_app_windows_detail),
        icon = R.drawable.ic_window,
        onClick = onOpen,
        trailing = {
            Text(
                appWindowsStateWord(mode),
                style = MaterialTheme.typography.labelLarge,
                color = LocalPalette.current.onSurfaceMuted.toColor(),
                maxLines = 1,
            )
        },
    )
}

/** The car display as it looks now. */
@Composable
private fun CarPreview(container: AppContainer, status: CarStatus, palette: Palette) {
    val car = status.profile ?: return
    val onCar by container.controller.carState.collectAsState()
    val layout = onCar.document ?: return
    SectionTitle(stringResource(R.string.car_preview_title))
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio((car.widthDp / car.heightDp).toFloat())
            .clip(Dash.control)
            .border(1.dp, palette.outline.toColor(), Dash.control),
    ) {
        DeskSurface(
            state = DashboardState(layout, palette),
            profile = car,
            environment = container.environment,
            onIntent = {},
            modifier = Modifier.fillMaxSize(),
            interactive = false,
        )
    }
}

/** A row that opens what is needed seldom under itself, and says whether it is open. [state] stands before the mark. */
@Composable
internal fun FoldRow(
    title: String,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    detail: String? = null,
    @DrawableRes icon: Int? = null,
    state: (@Composable () -> Unit)? = null,
) {
    ListRow(
        title = title,
        detail = detail,
        icon = icon,
        onClick = { onOpen(!open) },
        trailing = {
            if (state != null) {
                state()
                Spacer(Modifier.width(Dash.space2))
            }
            ExpandMark(open)
        },
    )
}

/** What a [FoldRow] opened. */
@Composable
internal fun Folded(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
        content = content,
    )
}

/** The cars shown before "Show all" while none is connected. */
private const val SHORT_CARS = 3

/** The row of a car nothing is remembered for yet. */
private const val UNLISTED = ""

/**
 * Every car something is remembered for, the connected one first, each behind one row with what is set for it: the layout
 * it opens with and, for the car the phone heard from last, its picture, touch, Park detection and what it shares. Hidden
 * until a car has connected.
 */
@Composable
private fun YourCars(
    container: AppContainer, status: CarStatus, projection: ProjectionState, named: List<String>,
    gear: MutableState<GearDeliveryView?>, overWireless: Boolean,
) {
    val scope = rememberCoroutineScope()
    val connected = connectedKey(status)
    // A car without a name is known by its picture alone, which is gone once it left.
    var last by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(connected) { if (connected != null) last = connected }
    var version by remember { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var all by rememberSaveable { mutableStateOf(false) }
    val rows by produceState<List<CarDefaultRow>?>(null, connected, status.carName, named, version) {
        value = withContext(Dispatchers.IO) {
            CarDefaultScreens.rows(container.carPreferences.all(), connected, status.carName, named)
        }
    }
    val list = rows ?: return
    val here = CarKeysFor.of(projection.carIdentity) ?: connected ?: last
    val heard = status.phase != CarLinkPhase.NONE || CarPictures.key(projection.carIdentity, projection.pictureOffer) != null
    val unlisted = heard && list.none { it.key == here }
    if (list.isEmpty() && !unlisted) return
    // The four-corner check covers the car display, so while it runs its Stop is not behind a closed row.
    val checking by container.carPictures.checking.collectAsState()
    val checked = checking && projection.phase == Phase.PROJECTING
    val settings: @Composable () -> Unit = {
        CarPictureSection(container, touchHint(projection, overWireless))
        if (status.phase != CarLinkPhase.NONE) ParkDetection(container, gear, connected = status.phase == CarLinkPhase.CONNECTED)
        CarOffers(container, status)
    }

    SectionTitle(stringResource(R.string.car_your_car_title))
    if (unlisted) {
        val shown = open == UNLISTED || checked
        FoldRow(
            projection.carIdentity?.describe() ?: stringResource(R.string.car_unknown_vehicle), shown,
            { open = if (it) UNLISTED else null },
            detail = if (status.phase != CarLinkPhase.NONE) stringResource(R.string.car_connected_now) else null,
            icon = R.drawable.ic_car,
        )
        if (shown) Folded {
            if (CarKeysFor.of(projection.carIdentity) == null) Body(stringResource(R.string.picture_unnamed), muted = true)
            settings()
        }
    }
    val short = if (connected != null || unlisted) 1 else SHORT_CARS
    // A button to show one more car would take the room of that car.
    val cut = !all && list.size > short + 1
    (if (cut) list.take(short) else list).forEach { row ->
        val shown = open == row.key || (checked && row.key == here)
        FoldRow(carTitle(row), shown, { open = if (it) row.key else null }, detail = carDetail(row), icon = R.drawable.ic_car)
        if (shown) Folded {
            if (CarDefaultScreens.label(row.key) !is CarLabel.Named) Body(stringResource(R.string.picture_unnamed), muted = true)
            SectionTitle(stringResource(R.string.car_opens_with))
            if (named.isEmpty()) {
                Body(stringResource(R.string.car_default_no_layouts), muted = true)
            } else {
                SettingsGroup(Modifier.selectableGroup()) {
                    (listOf<String?>(null) + named).forEach { option ->
                        ChoiceRow(option ?: stringResource(R.string.car_default_last), selected = row.chosen == option) {
                            scope.launch {
                                withContext(Dispatchers.IO) { container.carPreferences.setDefaultScreen(row.key, option) }
                                version++
                            }
                        }
                    }
                }
            }
            if (row.key == here) settings()
        }
    }
    if (cut) {
        SecondaryButton(stringResource(R.string.history_all, list.size), { all = true }, Modifier.fillMaxWidth())
    }
}

/** What `:car` says while the picture is up and no touch has come back; null otherwise. */
@Composable
private fun touchHint(projection: ProjectionState, overWireless: Boolean): String? {
    if (projection.phase != Phase.PROJECTING) return null
    val hint = CarScreenPresenter.diagnosis(projection)?.takeIf { it.code == DiagnosisCode.INPUT_NOT_WORKING.code } ?: return null
    return if (overWireless) stringResource(R.string.projection_touch) else hint.sentence
}

/** Only what is not the usual: that it is connected, a layout chosen for it, or a chosen one that is gone. */
@Composable
private fun carDetail(row: CarDefaultRow): String? {
    val chosen = row.chosen
    val missing = row.missing
    return when {
        missing != null -> stringResource(R.string.car_default_missing, missing)
        chosen != null -> stringResource(if (row.connected) R.string.car_default_layout_connected else R.string.car_default_layout, chosen)
        row.connected -> stringResource(R.string.car_connected_now)
        else -> null
    }
}

@Composable
private fun carTitle(row: CarDefaultRow): String {
    if (row.connected) return row.name ?: stringResource(R.string.car_unknown_vehicle)
    return when (val l = CarDefaultScreens.label(row.key)) {
        is CarLabel.Named -> l.text
        is CarLabel.UnnamedDisplay -> stringResource(R.string.car_unknown_vehicle_display, l.widthPx, l.heightPx)
        CarLabel.Unnamed -> stringResource(R.string.car_unknown_vehicle)
    }
}

/** Park detection behind a row with the last gear reported, which is not a claim that the car is parked now. */
@Composable
private fun ParkDetection(container: AppContainer, gear: MutableState<GearDeliveryView?>, connected: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    val v = gear.value
    val last = v?.explanation?.lastReport?.let { stringResource(gearLabel(it)) } ?: stringResource(R.string.gear_none_yet)
    FoldRow(
        stringResource(R.string.gear_title), open, { open = it },
        detail = if (v == null) stringResource(R.string.gear_loading) else stringResource(R.string.gear_last_value, last),
        icon = R.drawable.ic_speed,
    )
    if (open && v != null) Folded { ParkSettings(container, gear, v, connected) }
}

/**
 * How this car's Park is recognised, and the per-car setting: the last gear reported with why Park is or is not kept
 * (or, first, a lost sensor channel or a quiet car), Automatic or the two ways a car can report its gear, Reset
 * detection, and the movement-data limit. `:vehicle`'s own full sentences are under Connection details.
 */
@Composable
private fun ParkSettings(container: AppContainer, gear: MutableState<GearDeliveryView?>, v: GearDeliveryView, connected: Boolean) {
    val scope = rememberCoroutineScope()
    val key = v.carKey
    var saveFailed by remember(key) { mutableStateOf(false) }
    fun save(change: () -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { change() }
            saveFailed = !ok
            gear.value = withContext(Dispatchers.IO) { container.gearSettings.view(key) }
        }
    }

    val g = v.explanation
    // A lost sensor channel or a quiet car says more than the hold: it is the reason, with what follows from it. A
    // dropped link resets those, and the connection's own status says enough.
    val problem = if (connected) carDataProblem(g) else null
    StatusRow(
        stringResource(R.string.gear_last),
        g.lastReport?.let { stringResource(gearLabel(it)) } ?: stringResource(R.string.gear_none_yet),
        problem?.let { carDataText(it) } ?: stringResource(holdText(g.hold)),
        ready = g.hold == GearHoldCode.FRESH || g.held,
    )
    if (!v.canChange) {
        Body(stringResource(R.string.gear_no_key), muted = true)
        return
    }
    SettingsGroup(Modifier.selectableGroup()) {
        GearDeliverySetting.entries.forEach { option ->
            ChoiceRow(
                stringResource(settingLabel(option)), selected = v.setting == option, detail = stringResource(settingDetail(option)),
            ) { save { container.gearSettings.set(key, option) } }
        }
    }
    v.learned?.let { learned ->
        ListRow(
            title = stringResource(R.string.gear_reset),
            detail = stringResource(
                when (learned) {
                    LearnedDelivery.PERIODIC -> R.string.gear_learned_periodic
                    LearnedDelivery.ON_CHANGE -> R.string.gear_learned_on_change
                },
            ),
            icon = R.drawable.ic_undo,
            onClick = { save { container.gearSettings.forget(key) } },
        )
    }
    MovementDataRule(v.movementWithinMs) { within -> save { container.gearSettings.setMovementWithin(key, within) } }
    if (saveFailed) Text(
        stringResource(R.string.gear_save_failed),
        style = MaterialTheme.typography.bodyLarge, color = LocalPalette.current.warning.toColor(),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** What the connected car shares, behind one row: automations have nothing else to go by. */
@Composable
private fun CarOffers(container: AppContainer, status: CarStatus) {
    val source by container.carSources.collectAsState()
    val offers by source.sensorStatus.collectAsState()
    if (status.phase != CarLinkPhase.CONNECTED || offers.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    FoldRow(stringResource(R.string.car_offers_title), open, { open = it }, icon = R.drawable.ic_info)
    if (open) Folded {
        CarOffer.of(offers).forEach { o ->
            Body(stringResource(R.string.car_offer_line, stringResource(o.label), stringResource(o.state)), muted = !o.available)
        }
    }
}

/** The limits offered for the movement-data rule (the default among them); a stored value outside them is shown too. */
private val MOVEMENT_CHOICES_MS = listOf(5_000L, GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS, 30_000L, 60_000L)

/**
 * `:vehicle`'s movement-data limit for this car: Park is kept only while speed or driving status keeps arriving
 * within the time chosen. Always on; choosing the default stores no setting. The choices sit in one compact row.
 */
@Composable
private fun MovementDataRule(withinMs: Long, onChange: (Long?) -> Unit) {
    val palette = LocalPalette.current
    Text(
        stringResource(R.string.car_data_rule_title),
        style = MaterialTheme.typography.titleMedium,
        color = palette.onSurface.toColor(),
        modifier = Modifier.padding(top = Dash.space2),
    )
    Body(stringResource(R.string.car_data_rule_detail), muted = true)
    Row(Modifier.selectableGroup().fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
        (MOVEMENT_CHOICES_MS + withinMs).distinct().sorted().forEach { ms ->
            val isDefault = ms == GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS
            val selected = withinMs == ms
            val seconds = (ms / 1_000).toInt()
            val description = stringResource(R.string.car_data_rule_within, seconds)
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = targetSize())
                    .clip(Dash.control)
                    .background((if (selected) palette.accent else palette.surfaceRaised).toColor())
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onChange(if (isDefault) null else ms) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.car_data_rule_choice, seconds),
                    style = MaterialTheme.typography.titleMedium,
                    color = (if (selected) palette.onAccent else palette.onSurface).toColor(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (withinMs != GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS) Body(
        stringResource(R.string.car_data_rule_default, (GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS / 1_000).toInt()),
        muted = true,
    )
}

/**
 * Everything a person reporting a problem needs, collapsed behind one row: the connection and its state, the last
 * diagnosis with its code, the car display and the key it is remembered under, `:vehicle`'s own sentences about Park,
 * what the car is sending, every pre-flight check with its code, the startup marks, and in debug builds where the
 * simulated car is. [more] follows the history.
 */
@Composable
private fun ConnectionDetails(
    container: AppContainer,
    sourceLabel: String,
    wireless: WirelessStatus?,
    projection: ProjectionState,
    status: CarStatus,
    gear: MutableState<GearDeliveryView?>,
    preflight: List<PreflightLine>?,
    more: @Composable () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    FoldRow(
        stringResource(R.string.car_details_title), open, { open = it },
        detail = stringResource(R.string.car_details_hint), icon = R.drawable.ic_info,
    )
    if (open) Folded {
        ConnectionHistorySection(container)
        more()
        ConnectionFacts(container, sourceLabel, wireless, projection, status, gear, preflight)
    }
}

@Composable
private fun ConnectionFacts(
    container: AppContainer,
    sourceLabel: String,
    wireless: WirelessStatus?,
    projection: ProjectionState,
    status: CarStatus,
    gear: MutableState<GearDeliveryView?>,
    preflight: List<PreflightLine>?,
) {
    SectionTitle(stringResource(R.string.car_details_now))
    val label = if (wireless != null) stringResource(R.string.car_source_wireless) else sourceLabel
    Body(stringResource(R.string.car_details_source, label), muted = true)
    if (wireless != null && wireless.milestones.isNotEmpty()) {
        val ended = stringResource(R.string.projection_setup_end)
        val times = wireless.milestones.entries.joinToString(", ") { (step, ms) ->
            val label = if (step == WirelessStage.IDLE) ended else step.name
            "$label +$ms ms"
        }
        Body(stringResource(R.string.projection_wireless_timing, times), muted = true)
    }
    val stage = wireless?.failure ?: wireless?.stage
    // Until projection starts, the shared state may still hold a previous USB session and its diagnosis.
    if (stage != null && stage != WirelessStage.SESSION) {
        Body(stringResource(R.string.car_details_state, stage.name), muted = true)
        return
    }
    Body(stringResource(R.string.car_details_state, projection.phase.name), muted = true)
    CarScreenPresenter.diagnosis(projection)?.let { d ->
        StatusRow(
            d.title ?: stringResource(if (projection.link is LinkState.Streaming) R.string.car_details_touch else R.string.car_details_problem),
            d.code,
            (listOf(d.sentence) + d.actions).joinToString(" "),
            // A stop, an unplug or the car ending it is not a fault: its code is not in the warning colour.
            ready = DiagnosisCode.entries.firstOrNull { it.code == d.code }?.failure == false,
        )
    }
    projection.outputFailure?.let { Body(it, muted = true) }
    status.profile?.let { car ->
        Body(
            stringResource(
                R.string.car_details_display,
                car.widthPx, car.heightPx, car.densityDpi, formatDp(car.widthDp), formatDp(car.heightDp),
            ),
            muted = true,
        )
        Body(stringResource(R.string.car_details_key, CarKeysFor.preferences(status.identity, car)), muted = true)
    }
    gear.value?.explanation?.let { g ->
        Body(stringResource(R.string.car_details_gear, g.holdCode, g.modeCode, g.sourceCode), muted = true)
        Body(g.sentence, muted = true)
        Body(g.deliverySentence, muted = true)
        g.learnedSentence?.let { Body(it, muted = true) }
        val sending = if (status.phase == CarLinkPhase.CONNECTED) CarDataPresenter.lines(g) else emptyList()
        if (sending.isNotEmpty()) {
            SectionTitle(stringResource(R.string.car_details_sending))
            sending.forEach { Body(carDataText(it), muted = true) }
        }
    }
    if (!preflight.isNullOrEmpty()) {
        SectionTitle(stringResource(R.string.car_details_checks))
        preflight.forEach { l ->
            StatusRow(
                l.title,
                l.code ?: stringResource(if (l.known) R.string.car_details_fine else R.string.car_details_not_checked),
                l.sentence,
                ready = l.code == null,
            )
        }
    }
    if (projection.timeline.isNotEmpty()) {
        val origin = projection.timeline.first().second
        readyMillis(projection.timeline)?.let { ms ->
            Body(stringResource(R.string.projection_ready_time, ms), muted = true)
        }
        Body(
            stringResource(
                R.string.car_details_startup,
                projection.timeline.joinToString(", ") { (mark, ms) -> "${mark.name} +${ms - origin} ms" },
            ),
            muted = true,
        )
    }
    if (container.developer != null) Body(stringResource(R.string.car_sim_detail), muted = true)
}

/**
 * Android 13+ hides the projection notification (and its Disconnect) until the person allows notifications. It is
 * asked for here, when it matters and can be explained: when the person turns the car display on or looks for a car,
 * never at app start and never on Home. Whatever the answer, the action goes ahead; a denial is fine (projection still
 * runs and Disconnect stays on this page) and is said plainly. Android itself stops showing the prompt after the person
 * declined twice.
 */
private class NotificationAsk(private val check: () -> Boolean) {
    var granted by mutableStateOf(check())
        private set
    var asked by mutableStateOf(false)
        private set

    /** Shows Android's prompt; set by [rememberNotificationAsk] on every composition. */
    var prompt: (() -> Unit)? = null
    private var pending: (() -> Unit)? = null

    fun askThen(action: () -> Unit) {
        val show = prompt
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted || asked || show == null) return action()
        asked = true
        pending = action
        show()
    }

    /** Asks again, or opens Android's page once it no longer asks; set like [prompt]. */
    var ask: (() -> Unit)? = null

    fun turnOn() {
        ask?.invoke()
    }

    /** Looks again, after Android's settings may have been in front. */
    fun look() {
        granted = check()
    }

    fun answered() {
        look()
        val action = pending
        pending = null
        action?.invoke()
    }

    /** Say that notifications are off once the person was asked here, or while a session runs without them. */
    fun showDenied(linkLive: Boolean): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !granted && (asked || linkLive)
}

@Composable
private fun rememberNotificationAsk(): NotificationAsk {
    val context = LocalContext.current
    val ask = remember {
        NotificationAsk {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ask.answered() }
    ask.prompt = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val again = rememberNotificationPermission(ask::look)
    ask.ask = { again() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ask.look() }
    return ask
}

private fun headlineText(h: CarHeadline): Int = when (h) {
    CarHeadline.NOT_CONNECTED -> R.string.car_phase_idle
    CarHeadline.LOOKING -> R.string.car_phase_waiting
    CarHeadline.ALLOW_ACCESS -> R.string.car_phase_permission
    CarHeadline.CONNECTING -> R.string.car_phase_connecting
    CarHeadline.WAITING_FOR_CAR_SCREEN -> R.string.car_phase_car_screen
    CarHeadline.CONNECTED -> R.string.car_companion_usb
    CarHeadline.RECONNECTING -> R.string.car_phase_reconnecting
    CarHeadline.DISCONNECTING -> R.string.car_phase_stopping
    CarHeadline.DISCONNECTED -> R.string.car_phase_ended
}

private fun settingLabel(s: GearDeliverySetting): Int = when (s) {
    GearDeliverySetting.AUTOMATIC -> R.string.gear_setting_automatic
    GearDeliverySetting.PERIODIC -> R.string.gear_setting_periodic
    GearDeliverySetting.ON_CHANGE -> R.string.gear_setting_on_change
}

private fun settingDetail(s: GearDeliverySetting): Int = when (s) {
    GearDeliverySetting.AUTOMATIC -> R.string.gear_setting_automatic_detail
    GearDeliverySetting.PERIODIC -> R.string.gear_setting_periodic_detail
    GearDeliverySetting.ON_CHANGE -> R.string.gear_setting_on_change_detail
}

private fun gearLabel(p: GearPosition): Int = when (p) {
    GearPosition.PARK -> R.string.car_gear_park
    GearPosition.REVERSE -> R.string.car_gear_reverse
    GearPosition.NEUTRAL -> R.string.car_gear_neutral
    GearPosition.DRIVE -> R.string.car_gear_drive
}
